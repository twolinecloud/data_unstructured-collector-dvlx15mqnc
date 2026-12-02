package egovframework.unstructured.collector.image.batch;

import egovframework.unstructured.collector.common.config.VoiceDirState;
import egovframework.unstructured.collector.common.config.VoiceProperties;
import egovframework.unstructured.collector.common.inbound.ArrivalReconciler;
import egovframework.unstructured.collector.common.inbound.InboundCleaner;
import egovframework.unstructured.collector.common.inbound.InboundConfig;
import egovframework.unstructured.collector.common.inbound.InboundFolderStatus;
import egovframework.unstructured.collector.common.inbound.InboundKey;
import egovframework.unstructured.collector.common.inbound.InboundKind;
import egovframework.unstructured.collector.common.inbound.InboundMissLedger;
import egovframework.unstructured.collector.common.inbound.PollingArrivalReconciler;
import egovframework.unstructured.collector.common.inbound.Reconciled;
import egovframework.unstructured.collector.common.inbound.SourceFileAcquirer;
import egovframework.unstructured.collector.common.inbound.WaitBudget;
import egovframework.unstructured.collector.common.inbound.WaitPolicy;
import egovframework.unstructured.collector.common.logging.LogCollectorClient;
import egovframework.unstructured.collector.common.model.BatchWindow;
import egovframework.unstructured.collector.common.model.StepType;
import egovframework.unstructured.collector.common.util.InmatePidGenerator;
import egovframework.unstructured.collector.image.config.AdminDb;
import egovframework.unstructured.collector.image.config.ImageProperties;
import egovframework.unstructured.collector.image.model.ImageOutcome;
import egovframework.unstructured.collector.image.model.ImageStage;
import egovframework.unstructured.collector.image.model.ImageTarget;
import egovframework.unstructured.collector.image.source.ImageSourceService;
import egovframework.unstructured.collector.image.store.ImageFileStore;
import egovframework.unstructured.collector.image.store.InmatePhotoRepository;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.regex.Pattern;

/** 수용자 이미지 수집 — 보라미 조회 → 파일 확보(지금은 브로커 수신) → 이미지 확인(복호화는 기본 생략 · {@code image.decrypt}) → 저장 → Admin DB 매핑. */
@Log4j2
@Service
@RequiredArgsConstructor
public class ImageCollectService {

    /** 실행 ID 시각 — 밀리초까지. */
    private static final DateTimeFormatter EXEC_DATE = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final DateTimeFormatter EXEC_TIME = DateTimeFormatter.ofPattern("HHmmssSSS");
    private static final String CANCELED = "중단됨 — 사용자가 배치를 멈췄습니다";
    /** 결과에 싣는 건별 목록 상한 — 수천 건 배치의 응답이 커지지 않게. */
    private static final int OUTCOME_LIMIT = 300;
    /** 키 중복 오류 — PostgreSQL · H2 · 스프링 예외 이름. 멱등 UPSERT 면 나오지 않아야 한다. */
    private static final Pattern DUP_KEY = Pattern.compile(
            "duplicate key|DuplicateKey|primary key violation|unique constraint|Unique index", Pattern.CASE_INSENSITIVE);

    private final ImageSourceService source;
    /** 사진 파일 확보 — 지금은 XVARM 브로커(BROKER · SIM 검증이면 수집기 내장 Mock). */
    private final SourceFileAcquirer acquirer;
    private final ImageFileStore store;
    private final InmatePhotoRepository repo;
    private final ImageProperties props;
    private final AdminDb adminDb;
    /** 단계별 실행 기록(6번 탭) — 조회 첫 페이지 · 첫 건(표본)의 실제 SQL · cURL · 파일 명령과 결과. */
    private final ImageTrace trace;
    /** 더미 키 표식 장애 — 교정번호에 표식(CF·AF·SF)을 단 건을 그 단계에서 한 번만 실패시킨다(수신 · 복호화 · 매핑). */
    private final egovframework.unstructured.collector.mock.ScenarioFaults scenarioFaults;
    /** 처리 이력 T1 · T2 · T4 — 음성과 같은 로그 컬렉터 API. */
    private final LogCollectorClient logCollector;
    /** T4 INMATE_PID — 교정번호를 그대로 남기지 않는다(음성과 같은 가명화). */
    private final InmatePidGenerator pidGenerator;
    /** 데이터 구분(C01) · 시험 작업 ID — 음성 설정을 그대로 쓴다(비정형 단일 진입점). */
    private final VoiceProperties voiceProps;
    /** 작업 폴더 — 사진 미도착 장부({@value #MISS_LEDGER}) 자리. */
    private final VoiceDirState dirs;
    /** 운영 보호 — 운영 프로필에서 시험 실행 · 시험용 옵션을 거절한다. */
    private final egovframework.unstructured.collector.common.config.TestRunGuard testRunGuard;

    /** 사진 미도착 장부 — 작업 폴더 아래. DOC_ID 만 적는다(교정번호 없음). */
    static final String MISS_LEDGER = "inbound/photo-missing.tsv";
    /** 같은 사진이 이 일수 이상 연속으로 동기화 폴더에 없으면 경고 한 줄로 묶는다(계획서 2.3.4 끝). */
    static final int REPEAT_MISS_DAYS = 3;
    /** 미도착 장부를 남겨 두는 최소 일수 — 보관 기간이 더 길면 그만큼. */
    private static final int LEDGER_KEEP_MIN_DAYS = 7;

    /** T1 작업명 — 컬렉터 {@code JobId} 열거형에 없는 작업이라 이름을 함께 보낸다. 긴급 재처리가 이 이름으로 이미지 배치를 알아본다. */
    public static final String JOB_NM = "수용자 이미지 수집";

    private final AtomicBoolean running = new AtomicBoolean();
    /** 이번 실행에서 표본(첫 건)을 이미 잡았는가 — 워커가 여럿이어도 한 건만 적는다. */
    private final AtomicBoolean sampleTaken = new AtomicBoolean();

    @Schema(description = "수용자 이미지 수집 조건")
    public record ImageRunRequest(
            @Schema(description = "이 수용자들만(비우면 전체)", example = "[\"2023000001\"]") List<String> corrNos,
            @Schema(description = "이 접두의 수용자만 — 시뮬레이션(SIMIMG)", example = "") String corrNoPrefix,
            @Schema(description = "최대 수용자 수(비우면 전체 — image.chunk-size 씩 끝까지)", example = "100") Integer limit,
            @Schema(description = "워커 수(비우면 image.workers)", example = "4") Integer workers,
            @Schema(description = "변경 없는 건도 다시 받는다", example = "false") Boolean force,
            @Schema(description = "건당 가상 처리 지연(ms) — 성능 시험용. 실제로 기다린다", example = "0") Long virtualLatencyMs,
            @Schema(hidden = true) String triggerBy,
            @Schema(hidden = true) Boolean testRun,
            /** SIM 검증 — 설정 브로커 대신 수집기 내장 Mock 브로커로 받는다(원본이 수집기 저장소에만 있다) */
            @Schema(hidden = true) Boolean simBroker,
            /** 의도적 실패(주입) — 교정번호 → 실패시킬 단계. 시험 실행({@code testRun})에서만 쓴다 */
            @Schema(hidden = true) Map<String, ImageStage> injectFailures
    ) {}

    /** 한 번의 결과. */
    public record ImageRunResult(
            String execId, String triggerBy, int workers, int total, int success, int fail, int skipped,
            int inserted, int updated, int stale, long elapsedMs, boolean canceled,
            List<Map<String, Object>> stages, List<ImageOutcome> outcomes, boolean outcomesTruncated,
            String outputRoot, String mapTable, Map<String, String> sourceTables,
            /** 실제로 받은 브로커 — 설정 모드, 또는 SIM 검증이면 수집기 내장 Mock */
            String broker,
            /** 실패 중 의도적 실패(주입) 건수 — 실제 오류는 {@code fail - injectedFail} */
            int injectedFail,
            /** 실패 단계별 건수(단계 순) */
            Map<String, Integer> failByStage,
            /** 키 중복(PK) 오류로 실패한 건수 — 멱등 UPSERT 면 늘 0 이어야 한다 */
            int dupKeyFail,
            /** 매핑 방식 — ON CONFLICT(PostgreSQL) 또는 행 잠금 + INSERT/UPDATE(H2) */
            String upsertMode,
            /** 동기화 폴더(SYNCED) — 대조 · 장부 · 정리 한 줄. 브로커 방식이면 null */
            String inbound
    ) {}

    // 진행 — 화면이 폴링한다({@link #progress()})
    private final AtomicInteger done = new AtomicInteger();
    private final AtomicInteger success = new AtomicInteger();
    private final AtomicInteger fail = new AtomicInteger();
    private final AtomicInteger skipped = new AtomicInteger();
    private final AtomicInteger active = new AtomicInteger();
    private volatile boolean cancelRequested;
    private volatile String current;
    private volatile int total;
    private volatile String execId;
    private volatile long startedAt;
    /** 동기화 폴더 대조 진행 — '청크 2 · 사진 동기화 폴더 대조 1회 · 도착 1850/2000 · 다음 확인 5분 뒤'(기다리는 동안 화면이 멈춘 것처럼 보이지 않게). */
    private volatile String inboundProgress;

    public boolean isRunning() {
        return running.get();
    }

    /** 사진 파일 확보 상태(XVARM 제거 2-6 · 상태 API 의 브로커 칸을 대신한다) — 동기화 방식이면 사진 동기화 폴더 상태와 미도착 장부 건수, 브로커 방식이면 모드만. */
    public Map<String, Object> inboundStatus() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("mode", acquirer.mode());
        m.put("used", acquirer.reconcilesBatch());
        if (acquirer.reconcilesBatch()) {
            Clock clock = Clock.system(InboundConfig.KST);
            m.put("photo", InboundFolderStatus.describe(dirs.receivePhoto(), clock));
            Integer missing = null;
            try {
                missing = InboundMissLedger.load(Path.of(dirs.work()).resolve(MISS_LEDGER), clock).size();
            } catch (RuntimeException e) {
                log.warn("[Image] 미도착 장부를 읽지 못했다 — {}", e.getClass().getSimpleName());
            }
            m.put("missLedger", missing);
        }
        return m;
    }

    public Map<String, Object> progress() {
        Map<String, Object> m = new LinkedHashMap<>();
        boolean r = running.get();
        m.put("running", r);
        m.put("execId", execId);
        m.put("total", total);
        m.put("done", done.get());
        m.put("success", success.get());
        m.put("fail", fail.get());
        m.put("skipped", skipped.get());
        m.put("active", active.get());
        m.put("current", current);
        m.put("inbound", inboundProgress);
        m.put("cancelRequested", cancelRequested);
        m.put("elapsedMs", startedAt == 0 ? 0 : System.currentTimeMillis() - startedAt);
        return m;
    }

    /** 중단 — 처리 중인 건은 끝까지, 시작하지 않은 건은 '건너뜀'. */
    public boolean cancel() {
        if (!running.get()) {
            return false;
        }
        cancelRequested = true;
        return true;
    }

    /** 한 번 돈다 — 동기. 끝날 때까지 돌아오지 않는다. */
    public ImageRunResult run(ImageRunRequest req) {
        return run(req, null);
    }

    /** 이미지 수집 실행 — 실행 ID 를 받자마자 알린다(admin 긴급 재처리가 접수 응답에 실제 execId 를 싣는 데 쓴다). */
    public ImageRunResult run(ImageRunRequest req, BiConsumer<String, Boolean> onExecId) {
        return guarded(req, onExecId, null, null);
    }

    /** 통합 배치(음성 뒤)에서 — 음성과 같은 창으로 조회하고(1201 수집쿼리), 창 종류로 동기화 폴더 대기를 정한다({@link WaitPolicy}). */
    public ImageRunResult runForWindow(ImageRunRequest req, BatchWindow window) {
        return guarded(req, null, null, window);
    }

    /** 긴급 재처리 체인 — 로그 컬렉터가 같은 EXEC_ID 로 다시 연 이미지 배치로 돈다(창 = 원배치 T1 구간 · 없으면 창 없이). */
    public ImageRunResult runReopened(ImageRunRequest req, String reopenedExecId, List<com.fasterxml.jackson.databind.JsonNode> failedRows,
                                      BatchWindow window) {
        return guarded(req, null, new Reopen(reopenedExecId, failedRows == null ? List.of() : failedRows), window);
    }

    /** 다시 연 배치 — 실행 ID 와 원배치 T4 실패 행. */
    private record Reopen(String execId, List<com.fasterxml.jackson.databind.JsonNode> failedRows) {}

    /** 운영에서는 시험 실행 · 시험용 옵션을 받지 않는다. */
    private void requireNoTestOptions(ImageRunRequest req) {
        if (!testRunGuard.blocked()) {
            return;
        }
        List<String> opts = testOptionsOf(req);
        if (!opts.isEmpty()) {
            testRunGuard.reject("이미지 수집 · triggerBy=" + req.triggerBy() + " · 시험용 옵션 " + opts);
        }
    }

    /** 시험 실행 · 시험용 옵션(SIM 접두 · 건수 상한 · 워커 수 · 가상 지연 · 장애 주입) — 교정번호 지정 · force 는 운영 옵션이라 뺀다. */
    static List<String> testOptionsOf(ImageRunRequest req) {
        List<String> opts = new ArrayList<>();
        if (req == null) {
            return opts;
        }
        if (Boolean.TRUE.equals(req.testRun())) {
            opts.add("testRun");
        }
        if (Boolean.TRUE.equals(req.simBroker())) {
            opts.add("simBroker");
        }
        if (req.injectFailures() != null && !req.injectFailures().isEmpty()) {
            opts.add("injectFailures");
        }
        if (req.corrNoPrefix() != null && !req.corrNoPrefix().isBlank()) {
            opts.add("corrNoPrefix");
        }
        if (req.limit() != null) {
            opts.add("limit");
        }
        if (req.workers() != null) {
            opts.add("workers");
        }
        if (req.virtualLatencyMs() != null && req.virtualLatencyMs() > 0) {
            opts.add("virtualLatencyMs");
        }
        return opts;
    }

    private ImageRunResult guarded(ImageRunRequest req, BiConsumer<String, Boolean> onExecId, Reopen reopen, BatchWindow window) {
        requireNoTestOptions(req);
        if (!running.compareAndSet(false, true)) {
            throw new IllegalStateException("수용자 이미지 수집이 이미 돌고 있습니다 — " + execId);
        }
        try {
            return runInternal(req == null ? new ImageRunRequest(null, null, null, null, null, null, null, null, null, null) : req,
                    onExecId, reopen, window);
        } finally {
            running.set(false);
            current = null;
            active.set(0);
        }
    }

    private ImageRunResult runInternal(ImageRunRequest req, BiConsumer<String, Boolean> onExecId, Reopen reopen,
                                       BatchWindow window) {
        long t0 = System.currentTimeMillis();
        // SIM(SIMIMG…)은 시뮬레이터 시험 전용이다(2026-10-02 결정) — 그 접두로 돌리면 늘 시험 실행(TST 이력)으로 남긴다
        boolean test = Boolean.TRUE.equals(req.testRun()) || isSimPrefix(req.corrNoPrefix());
        String trigger = req.triggerBy() == null ? "MANUAL" : req.triggerBy();
        int workers = Math.max(1, Math.min(64, req.workers() != null ? req.workers() : props.workers()));
        long virtualMs = req.virtualLatencyMs() == null ? 0L : Math.max(0L, Math.min(600_000L, req.virtualLatencyMs()));
        boolean force = Boolean.TRUE.equals(req.force());
        // SIM 검증이면 수집기 안의 흉내로 받는다(브로커 방식 = 내장 Mock 브로커) — 설정 브로커(개발계 REST·DUMMY)는 SIM 원본을 읽을 수 없다
        boolean sim = Boolean.TRUE.equals(req.simBroker());
        String brokerLabel = acquirer.photoSourceLabel(sim);
        // 의도적 실패(주입) — 명시적 시험 실행(6번 탭)에서만.
        Map<String, ImageStage> inject = Boolean.TRUE.equals(req.testRun()) && req.injectFailures() != null
                ? Map.copyOf(req.injectFailures()) : Map.of();

        // ── T1 — 로그 컬렉터가 채번한다(UNSTRUCTURED → UNS · 시험 → TST). 미연동이면 로컬 ID(같은 자리에 UNS/TST) ──
        //   창이 있으면 훑은 구간을 남긴다 — 긴급 재처리가 같은 창으로 다시 조회한다(음성과 같은 방식)
        LocalDateTime now = LocalDateTime.now();
        String collectorExecId = reopen != null ? reopen.execId()
                : logCollector.createBatch(test ? voiceProps.batch().testJobId() : props.jobId(),
                        test ? JOB_NM + "(시험)" : JOB_NM, voiceProps.batch().dataTypeCd(), execTypeOf(trigger), trigger,
                        window == null ? null : window.from(), window == null ? null : window.recordedEnd(now));
        execId = collectorExecId != null ? collectorExecId : now.format(EXEC_DATE) + (test ? "TST" : "UNS") + now.format(EXEC_TIME);
        if (onExecId != null) {
            try {
                onExecId.accept(execId, collectorExecId != null);
            } catch (RuntimeException e) {
                log.warn("[Image] execId 알림 실패(배치는 계속) — {}", e.getMessage());
            }
        }
        StepLog steps = new StepLog(execId);
        trace.begin(execId);
        sampleTaken.set(false);
        startedAt = t0;
        cancelRequested = false;
        done.set(0);
        success.set(0);
        fail.set(0);
        skipped.set(0);
        active.set(0);
        total = 0;
        inboundProgress = null;
        ImageMetrics m = new ImageMetrics();
        // 동기화 폴더 — 기다리는 정도는 배치 종류로(재처리 = reopen-rounds 회 · 주기 창 = 한 번 · 그 밖 = 예산 안에서 다시)
        PhotoSync sync = new PhotoSync(WaitPolicy.of(window == null ? null : window.label(), reopen != null));
        log.info("[Image] 시작 — execId={} · 워커 {} · 확보 {} · 창 {} · 조건 corrNos={} prefix={} limit={} force={}{}{}", execId, workers,
                acquirer.mode() + (sim ? " — 받은 곳 " + brokerLabel : ""), window == null ? "없음(전원)" : window,
                req.corrNos() == null ? "전체" : req.corrNos().size() + "명", req.corrNoPrefix(), req.limit(), force,
                virtualMs > 0 ? " · 가상 지연 " + virtualMs + "ms" : "",
                inject.isEmpty() ? "" : " · 의도적 실패 주입 " + inject.size() + "건");

        // ── 1 · 최신 이미지 조회 — CORR_NO 커서로 청크(image.chunk-size)씩, 0건이 나올 때까지 끝까지 ─────────────
        //   청크마다 조회 → 2·3 문서ID · FILEKEY → 기존 매핑 → 워커 N개 처리. 메모리에는 결과만 쌓인다(대상 전부를 먼저 올리지 않는다)
        int chunkSize = Math.max(1, props.chunkSize());
        ImageSourceService.Cursor cursor = source.open(
                new ImageSourceService.Selection(req.corrNos(), req.corrNoPrefix(), req.limit(), window), chunkSize);
        List<ImageTarget> targets = new ArrayList<>();
        List<ImageOutcome> outcomes = new ArrayList<>();
        boolean canceled = false;
        String queryError = null;
        long withKey = 0;
        ExecutorService pool = null;
        AtomicInteger seq = new AtomicInteger();
        try {
            while (!cancelRequested) {
                List<ImageTarget> chunk;
                try {
                    long s = ImageMetrics.start();
                    List<ImageTarget> latest = cursor.next();
                    m.add(ImageStage.QUERY, s);
                    if (latest.isEmpty()) {
                        log.info("[Image] 청크 {} — 조회 0건 · 조회 끝(누적 대상 {}명 · 처리 {}건)", cursor.chunks() + 1,
                                targets.size(), outcomes.size());
                        break;
                    }
                    // ── 2·3 · 문서ID · FILEKEY 추출 ─────────────────────────────────────
                    s = ImageMetrics.start();
                    chunk = source.attachFileKeys(latest);
                    m.add(ImageStage.FILEKEY, s);
                } catch (RuntimeException e) {
                    if (targets.isEmpty()) {
                        // 첫 청크 조회에서 죽었다 — 열어 둔 T2 COLLECT · T1 을 실패로 닫고 던진다(RUNNING 으로 남기지 않는다)
                        String err = LogCollectorClient.FileProcReq.errStackOf(StepType.COLLECT,
                                e.getClass().getSimpleName() + ": " + shorten(rootMessage(e)));
                        steps.failCollect(err);
                        logCollector.finishBatch(execId, "FAIL", (int) ((System.currentTimeMillis() - t0) / 1000), 0L, 0L, 0L, err);
                        throw e;
                    }
                    // 중간 청크 조회에서 죽었다 — 여기까지 처리한 건은 이력에 남기고, 배치는 성공으로 닫지 않는다
                    queryError = LogCollectorClient.FileProcReq.errStackOf(StepType.COLLECT,
                            "청크 " + (cursor.chunks() + 1) + " 조회 실패(마지막 교정번호 " + cursor.lastCorrNo() + ") — "
                                    + e.getClass().getSimpleName() + ": " + shorten(rootMessage(e)));
                    log.error("[Image] 청크 {} 조회 실패 — 남은 대상은 다음 실행에서 · 마지막 교정번호 {} ({})", cursor.chunks() + 1,
                            cursor.lastCorrNo(), e.toString());
                    break;
                }
                total += chunk.size();
                long keyed = chunk.stream().filter(t -> t.fileKey() != null).count();
                withKey += keyed;

                // 이미 매핑된 사진 — 변경 없는 건은 다시 받지 않는다(매핑 조회 실패는 이 청크 전건 다시 받기로)
                Map<String, InmatePhotoRepository.Mapped> known;
                try {
                    known = repo.findMapped(chunk.stream().map(ImageTarget::corrNo).toList());
                } catch (Exception e) {
                    log.warn("[Image] 기존 매핑 조회 실패 — 이 청크 전건 새로 받는다 ({})", e.getMessage());
                    known = Map.of();
                }

                // ── 건마다 — 워커 N개(풀은 실행 동안 하나) ───────────────────────────────
                if (pool == null) {
                    pool = Executors.newFixedThreadPool(Math.min(workers, chunk.size()), r -> {
                        Thread th = new Thread(r, "image-worker-" + seq.incrementAndGet());
                        th.setDaemon(true);
                        return th;
                    });
                }
                Map<String, InmatePhotoRepository.Mapped> mappedNow = known;
                // 동기화 폴더 방식이면 이 청크의 받을 건을 폴더와 한 번에 맞춘다 — 대기 예산은 배치 하나가 같이 쓴다(계획서 2.3.1).
                Reconciled chunkInbound = sync.reconcile(cursor.chunks(), chunk, mappedNow, force, m);
                List<Future<ImageOutcome>> futures = new ArrayList<>(chunk.size());
                for (ImageTarget t : chunk) {
                    futures.add(pool.submit(() -> {
                        if (cancelRequested) {
                            return count(ImageOutcome.skipped(t, CANCELED));
                        }
                        active.incrementAndGet();
                        current = t.shortId();
                        try {
                            return count(processOne(t, mappedNow.get(t.corrNo()), force, virtualMs, m, sim, inject.get(t.corrNo()),
                                    steps, chunkInbound));
                        } catch (Throwable e) {
                            // processOne 은 예외를 밖으로 던지지 않는다 — 그래도 새면 이 건만 실패로 두고 다음 건을 계속한다
                            log.error("[Image] 처리 중 예기치 못한 오류 — {} ({})", t.shortId(), e.toString(), e);
                            return count(ImageOutcome.fail(t, ImageStage.ACQUIRE, e.getClass().getSimpleName() + ": "
                                    + shorten(rootMessage(e)), 0L));
                        } finally {
                            active.decrementAndGet();
                        }
                    }));
                }
                List<ImageOutcome> chunkOut = new ArrayList<>(chunk.size());
                for (int i = 0; i < futures.size(); i++) {
                    chunkOut.add(await(futures.get(i), chunk.get(i)));
                }
                targets.addAll(chunk);
                outcomes.addAll(chunkOut);
                log.info("[Image] 청크 {} — 조회 {}명(FILEKEY {}){} · 성공 {} · 실패 {} · 건너뜀 {} | 누적 대상 {}명 · 성공 {} · 실패 {} · 건너뜀 {} · 커서 {}",
                        cursor.chunks(), chunk.size(), keyed,
                        chunkInbound.used() ? " · 동기화 폴더[" + chunkInbound.summary() + "]" : "",
                        chunkOut.stream().filter(ImageOutcome::isSuccess).count(),
                        chunkOut.stream().filter(ImageOutcome::isFail).count(),
                        chunkOut.stream().filter(o -> "SKIPPED".equals(o.status())).count(),
                        outcomes.size(), success.get(), fail.get(), skipped.get(), cursor.lastCorrNo());
            }
            canceled = cancelRequested;
        } finally {
            if (pool != null) {
                pool.shutdown();
            }
        }
        log.info("[Image] 대상 {}명({}청크 · 청크 크기 {}) — FILEKEY 확보 {}명 · {}", targets.size(), cursor.chunks(), chunkSize,
                withKey, source.tables());

        long ok = outcomes.stream().filter(ImageOutcome::isSuccess).count();
        long ng = outcomes.stream().filter(o -> "FAIL".equals(o.status())).count();
        long sk = outcomes.size() - ok - ng;
        long ins = outcomes.stream().filter(o -> "INSERTED".equals(o.mapResult())).count();
        long upd = outcomes.stream().filter(o -> "UPDATED".equals(o.mapResult())).count();
        long stl = outcomes.stream().filter(o -> "STALE".equals(o.mapResult())).count();
        long inj = outcomes.stream().filter(ImageOutcome::injected).count();
        long dup = outcomes.stream().filter(o -> o.isFail() && o.errMsg() != null && DUP_KEY.matcher(o.errMsg()).find()).count();
        Map<String, Integer> byStage = new LinkedHashMap<>();
        for (ImageStage st : ImageStage.values()) {
            int n = (int) outcomes.stream().filter(o -> o.isFail() && o.failedAt() == st).count();
            if (n > 0) {
                byStage.put(st.name(), n);
            }
        }
        // ── 처리 이력 — T2 마감(3단계 건수) · T4(처리한 사진 1장 = 1행) · T1 마감 ─────────────────────
        writeLogs(steps, targets, outcomes, canceled, queryError, t0, m, reopen);

        // ── 동기화 폴더 정리(SYNCED) — 미도착 장부 · 며칠째 없는 건 묶기 · 끝난 DOC_ID 의 파일 삭제 · 보관 기간 청소 ─────
        //   다른 수용자가 같은 사진(DOC_ID)을 쓸 수 있어, 이 실행이 그 DOC_ID 를 쓰는 건을 모두 봤을 때만 지운다(계획서 2.3.3)
        boolean wholeScope = !canceled && queryError == null && (req.corrNos() == null || req.corrNos().isEmpty())
                && req.limit() == null && (req.corrNoPrefix() == null || req.corrNoPrefix().isBlank() || isSimPrefix(req.corrNoPrefix()));
        String inboundSummary = sync.finish(targets, outcomes, wholeScope);

        long elapsed = System.currentTimeMillis() - t0;
        log.info("[Image] 종료{} — execId={} · 대상 {} · 성공 {}(신규 {} · 갱신 {} · 옛 사진 {}) · 실패 {}{} · 건너뜀 {} · {}ms",
                canceled ? "(중단됨)" : "", execId, outcomes.size(), ok, ins, upd, stl, ng,
                inj > 0 ? "(주입 " + inj + " · 실제 " + (ng - inj) + ")" : "", sk, elapsed);
        boolean truncated = outcomes.size() > OUTCOME_LIMIT;
        return new ImageRunResult(execId, trigger, workers, outcomes.size(), (int) ok, (int) ng, (int) sk,
                (int) ins, (int) upd, (int) stl, elapsed, canceled, m.snapshot(),
                truncated ? List.copyOf(outcomes.subList(0, OUTCOME_LIMIT)) : outcomes, truncated,
                store.outputRoot().toString().replace('\\', '/'), adminDb.table(AdminDb.PHOTO_TABLE), source.tables(),
                brokerLabel, (int) inj, byStage, (int) dup, repo.upsertMode(), inboundSummary);
    }

    /** SIM 사진 접두({@code SIMIMG…})로만 도는 실행인가. */
    private static boolean isSimPrefix(String prefix) {
        return prefix != null && prefix.trim().startsWith(egovframework.unstructured.collector.image.sim.ImageSimulationService.PREFIX);
    }

    /** T1 EXEC_TYPE_CD — 스케줄러가 부른 것만 SCHEDULED, 나머지(바로 실행 · API · 시뮬레이터 · 재처리)는 MANUAL. */
    static String execTypeOf(String triggerBy) {
        return triggerBy != null && triggerBy.toUpperCase(java.util.Locale.ROOT).startsWith("SCHEDULE") ? "SCHEDULED" : "MANUAL";
    }

    /** 처리 이력을 남긴다 — T2 3단계 마감 · T4 · T1 마감. */
    private void writeLogs(StepLog steps, List<ImageTarget> targets, List<ImageOutcome> outcomes, boolean canceled,
                           String queryError, long t0,
                           ImageMetrics m, Reopen reopen) {
        long processed = outcomes.stream().filter(o -> !"SKIPPED".equals(o.status())).count();
        Map<StepType, Long> failAt = new java.util.EnumMap<>(StepType.class);
        for (ImageOutcome o : outcomes) {
            if (o.isFail()) {
                failAt.merge(stepOf(o), 1L, Long::sum);
            }
        }
        long ok = outcomes.stream().filter(ImageOutcome::isSuccess).count();
        long ng = outcomes.stream().filter(ImageOutcome::isFail).count();
        long collectErr = failAt.getOrDefault(StepType.COLLECT, 0L);
        long analyzeErr = failAt.getOrDefault(StepType.ANALYZE, 0L);
        long sendErr = failAt.getOrDefault(StepType.STORE, 0L);
        String topErr = queryError != null ? queryError : topErrStack(outcomes);
        steps.finishAll(processed, collectErr, processed - collectErr, analyzeErr, processed - collectErr - analyzeErr, sendErr,
                ok, topErr, System.currentTimeMillis() - t0, m);

        List<LogCollectorClient.FileProcReq> rows = new ArrayList<>((int) processed);
        for (int i = 0; i < outcomes.size(); i++) {
            ImageOutcome o = outcomes.get(i);
            if ("SKIPPED".equals(o.status())) {
                continue;   // 이번 배치가 처리한 건이 아니다 — 넣으면 정합성이 어긋난다
            }
            rows.add(fileProcOf(i < targets.size() ? targets.get(i) : null, o));
        }
        if (reopen != null) {
            rows.addAll(resolvedRows(reopen, outcomes, rows));
        }
        logCollector.createFileProcs(execId, rows);

        String sts = canceled ? "CANCELED" : ng == 0 ? "SUCCESS" : ok > 0 ? "PARTIAL" : "FAIL";
        if (queryError != null && !canceled) {
            // 중간 청크 조회 실패 — 남은 대상을 못 봤으니 성공으로 닫지 않는다
            sts = ok > 0 ? "PARTIAL" : "FAIL";
        }
        // T1 대상 건수 — 이미 최신 사진이 매핑돼 건너뛴 건('변경 없음' · '더 최신 사진')은 대상이 아니다(성공률이 깎이지 않게).
        long upToDate = outcomes.stream()
                .filter(o -> "SKIPPED".equals(o.status()) && !CANCELED.equals(o.errMsg())).count();
        long target = outcomes.size() - upToDate;
        if (reopen != null) {
            // 같은 실행 ID 로 다시 돈 배치 — T1 은 T4 최종 상태(원래 성공 + 해결된 실패)로 마감한다
            Map<String, Long> by = logCollector.fileStatusCounts(execId);
            if (by != null) {
                ok = by.getOrDefault("SUCCESS", 0L);
                ng = by.getOrDefault("FAIL", 0L);
                target = Math.max(target, by.values().stream().mapToLong(Long::longValue).sum());
                sts = canceled ? "CANCELED" : ng == 0 ? "SUCCESS" : ok > 0 ? "PARTIAL" : "FAIL";
                log.info("[Image] 다시 연 배치 {} — T4 최종 상태로 T1 마감: {} · 성공 {} · 실패 {}", execId, sts, ok, ng);
            }
        }
        logCollector.finishBatch(execId, sts, (int) ((System.currentTimeMillis() - t0) / 1000),
                target, ok, ng, ng == 0 && queryError == null ? null : topErr);
    }

    /** 다시 연 배치 — 원배치에서 실패였던 수용자가 지금 최신 사진으로 매핑돼 있으면(이번에 성공 · '변경 없음' · '더 최신 사진') 그 T4 행을 성공으로 덮어쓸 행. */
    private List<LogCollectorClient.FileProcReq> resolvedRows(Reopen reopen, List<ImageOutcome> outcomes,
                                                             List<LogCollectorClient.FileProcReq> written) {
        java.util.Set<String> resolved = new java.util.HashSet<>();
        for (ImageOutcome o : outcomes) {
            boolean mapped = o.isSuccess() || ("SKIPPED".equals(o.status()) && !CANCELED.equals(o.errMsg()));
            if (mapped && o.corrNo() != null) {
                resolved.add(pidGenerator.of(o.corrNo()));
            }
        }
        java.util.Set<String> already = new java.util.HashSet<>();
        written.forEach(r -> already.add(r.inmatePid() + "|" + r.recFileId()));
        List<LogCollectorClient.FileProcReq> out = new ArrayList<>();
        for (com.fasterxml.jackson.databind.JsonNode f : reopen.failedRows()) {
            String pid = f.path("inmate_pid").asText(null);
            String rec = f.path("rec_file_id").asText(null);
            if (pid == null || rec == null || !resolved.contains(pid) || !already.add(pid + "|" + rec)) {
                continue;
            }
            out.add(new LogCollectorClient.FileProcReq(rec, null, f.path("file_nm").asText(null), pid, 0L, "SUCCESS", null,
                    StepType.STORE.name()));
        }
        if (!out.isEmpty()) {
            log.info("[Image] 다시 연 배치 {} — 원래 실패 {}건 중 {}건이 지금 최신 사진으로 매핑돼 있어 성공으로 덮어쓴다",
                    reopen.execId(), reopen.failedRows().size(), out.size());
        }
        return out;
    }

    /** 실패한 세부 단계의 3단계 — 단계가 비어 있으면(워커 밖 예외) 수집으로 본다. */
    private static StepType stepOf(ImageOutcome o) {
        return o.failedAt() == null ? StepType.COLLECT : o.failedAt().stepType();
    }

    /** T4 한 행 — 사진 1장. */
    private LogCollectorClient.FileProcReq fileProcOf(ImageTarget t, ImageOutcome o) {
        String pid = pidGenerator.of(o.corrNo());
        String rec = t != null && t.imageCmmnFileId() != null && !t.imageCmmnFileId().isBlank() ? t.imageCmmnFileId()
                : t != null && t.docId() != null ? t.docId() : pid + "#" + o.imageSn();
        StepType step = o.isSuccess() ? StepType.STORE : stepOf(o);
        String path = null;
        String name = t == null ? null : t.fileName();
        if (o.isSuccess() && o.photoPath() != null) {
            int cut = o.photoPath().lastIndexOf('/');
            path = cut > 0 ? o.photoPath().substring(0, cut) : null;
            name = cut >= 0 ? o.photoPath().substring(cut + 1) : o.photoPath();
        }
        return new LogCollectorClient.FileProcReq(rec, path, name, pid, o.isSuccess() ? o.fileSize() : 0L,
                o.isSuccess() ? "SUCCESS" : "FAIL",
                o.isSuccess() ? null : LogCollectorClient.FileProcReq.errStackOf(step, o.errMsg()), step.name());
    }

    /** 대표 오류 — 실패 사유 중 가장 많은 것(T1 ERR_MSG). 실패가 없으면 null. */
    private static String topErrStack(List<ImageOutcome> outcomes) {
        Map<String, Integer> freq = new LinkedHashMap<>();
        Map<String, StepType> stepOfReason = new LinkedHashMap<>();
        for (ImageOutcome o : outcomes) {
            if (o.isFail() && o.errMsg() != null) {
                freq.merge(o.errMsg(), 1, Integer::sum);
                stepOfReason.putIfAbsent(o.errMsg(), stepOf(o));
            }
        }
        return freq.entrySet().stream().max(Map.Entry.comparingByValue())
                .map(e -> LogCollectorClient.FileProcReq.errStackOf(stepOfReason.get(e.getKey()), e.getKey())
                        + (freq.size() > 1 ? " (외 다른 사유 " + (freq.size() - 1) + "종)" : ""))
                .orElse(null);
    }

    /** 이번 실행의 T2 — COLLECT 는 시작에, ANALYZE · SEND 는 처음 닿을 때 연다(워커 여럿이 동시에 닿아도 한 번). */
    private final class StepLog {
        private final String execId;
        private final Map<StepType, String> ids = new java.util.EnumMap<>(StepType.class);

        StepLog(String execId) {
            this.execId = execId;
            open(StepType.COLLECT);
        }

        synchronized void open(StepType s) {
            if (!ids.containsKey(s)) {
                ids.put(s, logCollector.createStep(execId, s.seq(), s.name()));
            }
        }

        /** 원천 조회에서 죽었다 — 건을 하나도 만들지 못했으니 COLLECT 를 실패로 닫는다. */
        synchronized void failCollect(String err) {
            String id = ids.get(StepType.COLLECT);
            if (id != null) {
                logCollector.finishStep(id, "FAIL", 0, 0L, 0L, 0L, err);
            }
        }

        /** 열린 단계만 마감한다 — 건수 · 소요 시간(세부 단계 시간의 합, 실제 경과를 넘지 않게). */
        synchronized void finishAll(long collectIn, long collectErr, long analyzeIn, long analyzeErr, long sendIn, long sendErr,
                                    long sendOut, String err, long wallMs, ImageMetrics m) {
            finish(StepType.COLLECT, collectIn, collectIn - collectErr, collectErr, err, wallMs, m);
            finish(StepType.ANALYZE, analyzeIn, analyzeIn - analyzeErr, analyzeErr, err, wallMs, m);
            finish(StepType.STORE, sendIn, sendOut, sendErr, err, wallMs, m);
        }

        private void finish(StepType s, long in, long out, long errCnt, String err, long wallMs, ImageMetrics m) {
            if (!ids.containsKey(s)) {
                return;
            }
            String id = ids.get(s);
            String sts = errCnt == 0 ? "SUCCESS" : (out <= 0 ? "FAIL" : "PARTIAL");
            long ms = 0;
            for (ImageStage st : ImageStage.values()) {
                if (st.stepType() == s) {
                    ms += m.totalMs(st);
                }
            }
            int sec = (int) (Math.min(ms, wallMs) / 1000);
            if (id != null) {
                logCollector.finishStep(id, sts, sec, in, Math.max(0, out), errCnt, errCnt == 0 ? null : err);
            }
            log.info("[Image] T2 {} 마감 — {} in={} out={} err={} ({}초){}", s, sts, in, Math.max(0, out), errCnt, sec,
                    id == null ? "  [컬렉터 미연동 — 적재 안 됨]" : "");
        }
    }

    private ImageOutcome count(ImageOutcome o) {
        done.incrementAndGet();
        switch (o.status()) {
            case "SUCCESS" -> success.incrementAndGet();
            case "FAIL" -> fail.incrementAndGet();
            default -> skipped.incrementAndGet();
        }
        return o;
    }

    /** 한 건 — 받기 → (가상 지연) → 이미지 확인(복호화는 기본 생략) → 저장 → 매핑. */
    private ImageOutcome processOne(ImageTarget t, InmatePhotoRepository.Mapped cur, boolean force, long virtualMs,
                                    ImageMetrics m, boolean sim, ImageStage injectAt, StepLog steps, Reconciled inbound) {
        long t0 = System.currentTimeMillis();
        ImageOutcome decided = decideBeforeAcquire(t, cur, force);
        if (decided != null) {
            if (decided.isFail()) {
                m.error(ImageStage.FILEKEY);
            }
            return decided;
        }

        Path received = null;
        ImageStage step = ImageStage.ACQUIRE;
        // 표본 — 이번 실행에서 처음 수신까지 온 한 건만 단계별 실행 기록을 남긴다
        boolean sample = sampleTaken.compareAndSet(false, true);
        try {
            // ── 파일 확보(브로커 수신 · 동기화 폴더) ──
            long s = ImageMetrics.start();
            if (scenarioFaults.failOnce(egovframework.unstructured.collector.mock.FailureScenario.COLLECT_FAIL, t.corrNo())) {
                // 동기화 방식이면 '찾지 못함' 으로 옮겨 쓴다(계획서 2.3.4 — 시뮬레이터 장애 시험 유지)
                throw new IllegalStateException(acquirer.reconcilesBatch()
                        ? "동기화 폴더에 파일이 없다 — " + t.docId() + ".* [더미 시나리오 COLLECT_FAIL · 1회]"
                        : "XVARM 추출 실패 — 브로커가 이 건을 거부했습니다 [더미 시나리오 COLLECT_FAIL · 1회]");
            }
            SourceFileAcquirer.PhotoRequest req = new SourceFileAcquirer.PhotoRequest(t.docId(), t.fileKey(),
                    t.requestId(execId), t.receiveName(), sim, photoKey(t));
            received = acquirer.acquirePhoto(req, inbound,
                    () -> cancelRequested,
                    sample ? (title, kind, command, result) -> trace.add(ImageTrace.Step.RECEIVE, title, kind, command, result)
                            : null);
            if (sample) {
                trace.add(ImageTrace.Step.RECEIVE, acquirer.ownsReceivedFile()
                                ? "수신 폴더 도착 확인 — 쓰기가 끝날 때까지(크기 안정) 기다린 뒤"
                                : "동기화 파일 확인 — 대조 때 크기 그대로(읽기만 · 원본은 이 건에서 지우지 않음)", "SHELL",
                        "ls -la " + slash(received), lsLine(received));
            }
            m.add(ImageStage.ACQUIRE, s);
            injectIf(injectAt, ImageStage.ACQUIRE);

            steps.open(StepType.ANALYZE);   // T2 정제/분석 — 처음 닿을 때 연다
            // ── 가상 처리 지연(성능 시험) ──
            if (virtualMs > 0) {
                step = ImageStage.VIRTUAL;
                s = ImageMetrics.start();
                sleep(virtualMs);
                m.add(ImageStage.VIRTUAL, s);
            }

            // ── 이미지 확인 · 복호화(기본 생략 — 사진 평문 정책 image.decrypt=SKIP) ──
            step = ImageStage.DECRYPT;
            s = ImageMetrics.start();
            byte[] cipher = Files.readAllBytes(received);
            String skip = store.skipReason(t);
            byte[] plain = store.decrypt(t, cipher);
            if (scenarioFaults.failOnce(egovframework.unstructured.collector.mock.FailureScenario.ANALYZE_FAIL, t.corrNo())) {
                throw new IllegalStateException("받은 사진이 이미지가 아닙니다 — 매직 넘버 불일치 [더미 시나리오 ANALYZE_FAIL · 1회]");
            }
            m.add(ImageStage.DECRYPT, s);
            if (sample) {
                String fmt = String.valueOf(egovframework.unstructured.collector.image.model.ImageFormat.detect(plain));
                if (skip == null) {
                    trace.add(ImageTrace.Step.RECEIVE, "복호화 — 접견과 같은 RVS 키(AES/CBC) · 결과가 이미지인지 매직 넘버로 확인", "CODE",
                            "MediaDecryptor.decrypt(" + slash(received) + ")  // image.decrypt=ENC_YN · CMMN_FILE_ENC_YN=Y",
                            "입력 " + cipher.length + " bytes → 출력 " + plain.length + " bytes · 시작 바이트 " + hex(plain, 4)
                                    + " → " + fmt);
                } else {
                    trace.add(ImageTrace.Step.RECEIVE, "복호화 생략 — 받은 그대로 저장(" + skip + ") · 이미지인지 매직 넘버로만 확인",
                            "CODE",
                            "ImageFormat.detect(" + slash(received) + ")  // 복호화 안 함 · CMMN_FILE_ENC_YN=" + (t.encrypted() ? "Y" : "N"),
                            "입력 " + cipher.length + " bytes → 그대로 " + plain.length + " bytes · 시작 바이트 " + hex(plain, 4)
                                    + " → " + fmt);
                }
            }
            injectIf(injectAt, ImageStage.DECRYPT);

            // ── 저장 ──
            steps.open(StepType.STORE);   // T2 적재/전송 — 처음 닿을 때 연다
            step = ImageStage.SAVE;
            s = ImageMetrics.start();
            ImageFileStore.Saved saved = store.save(t, plain);
            m.add(ImageStage.SAVE, s);
            if (sample) {
                trace.add(ImageTrace.Step.MAP, "저장 — 임시 파일에 쓰고 원자적으로 옮김(같은 수용자의 옛 사진 파일은 지움)", "SHELL",
                        "ls -la " + slash(saved.path()) + "\nhead -c 4 " + slash(saved.path()) + " | od -An -tx1",
                        lsLine(saved.path()) + "\n " + hex(plain, 4));
            }
            injectIf(injectAt, ImageStage.SAVE);   // 저장 파일은 남는다 — 재실행이 원자적으로 덮어쓴다

            // ── DB 매핑 — 짧은 트랜잭션 하나(UPSERT). 돌아오면 커밋·반납이 끝나 있다 ──
            step = ImageStage.MAP;
            s = ImageMetrics.start();
            String path = saved.path().toString().replace('\\', '/');
            // filekey 자리(NOT NULL)는 확보 방식이 정한다 — 브로커 = XVARM FILEKEY(지금) · 동기화(2단계) = 받은 파일의 상대 경로
            InmatePhotoRepository.PhotoRow row = new InmatePhotoRepository.PhotoRow(
                    t.corrNo(), t.imageSn(), t.imageCmmnFileId(), t.docId(), acquirer.photoRecordKey(req, received), path,
                    saved.size(), saved.ext(), execId);
            InmatePhotoRepository.MapResult mr;
            // 커밋 전에 부른다 — 여기서 던지면 매핑이 롤백된다(의도적 실패 주입 · 더미 시나리오 SEND_FAIL)
            Runnable beforeCommit = () -> {
                injectIf(injectAt, ImageStage.MAP);
                if (scenarioFaults.failOnce(egovframework.unstructured.collector.mock.FailureScenario.SEND_FAIL, t.corrNo())) {
                    throw new IllegalStateException("Admin DB 매핑 실패 — 커밋 전 롤백 [더미 시나리오 SEND_FAIL · 1회]");
                }
            };
            try {
                mr = repo.upsert(row, beforeCommit);
            } catch (RuntimeException e) {
                if (sample) {
                    trace.add(ImageTrace.Step.MAP, "DB 매핑 UPSERT — 실패(트랜잭션 롤백 · 커넥션 반납)", "SQL",
                            repo.upsertSqlFor(row, java.sql.Timestamp.valueOf(LocalDateTime.now().withNano(0))),
                            e.getClass().getSimpleName() + ": " + shorten(rootMessage(e)));
                }
                throw e;
            }
            m.add(ImageStage.MAP, s);
            if (sample) {
                trace.add(ImageTrace.Step.MAP, "DB 매핑 UPSERT — 한 트랜잭션(커밋 뒤 커넥션 반납) · " + repo.upsertMode(), "SQL",
                        repo.upsertSqlFor(row, java.sql.Timestamp.valueOf(LocalDateTime.now().withNano(0))),
                        "→ " + mr.name() + (mr == InmatePhotoRepository.MapResult.INSERTED ? " (신규 INSERT)"
                                : mr == InmatePhotoRepository.MapResult.UPDATED ? " (UPSERT 덮어쓰기)" : " (옛 사진 — 덮지 않음)"));
                Map<String, Object> found = repo.find(t.corrNo());
                trace.add(ImageTrace.Step.MAP, "매핑 확인 — 방금 쓴 행", "SQL", repo.findSqlFor(t.corrNo()),
                        ImageTrace.table(List.of("corr_no", "image_sn", "photo_path", "file_size", "file_ext", "last_batch_exec_id",
                                "reg_dtm", "mod_dtm"), found.isEmpty() ? List.of() : List.of(found), found.isEmpty() ? 0 : 1, 1));
            }
            return ImageOutcome.success(t, mr.name(), path, saved.size(), saved.ext(), System.currentTimeMillis() - t0);
        } catch (InjectedFailureException e) {
            m.error(step);
            if (sample) {
                traceFailure(step, "의도적 실패(주입) — 이 건은 롤백되고 다음 건을 계속한다", e.getMessage());
            }
            log.info("[Image] 의도적 실패(주입) [{}] — {}", step, t.shortId());
            return ImageOutcome.injectedFail(t, step, e.getMessage(), System.currentTimeMillis() - t0);
        } catch (Exception | Error e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            m.error(step);
            String reason = e.getClass().getSimpleName() + ": " + shorten(rootMessage(e));
            if (sample) {
                traceFailure(step, "처리 실패 — 다음 건을 계속한다", reason);
            }
            log.warn("[Image] 처리 실패 [{}] — {} ({}) · 다음 건을 계속한다", step, t.shortId(), reason);
            return ImageOutcome.fail(t, step, reason, System.currentTimeMillis() - t0);
        } finally {
            // 브로커가 만든 사본은 성공·실패를 가리지 않고 지운다 — 사진은 저장소에만 남는다.
            if (received != null && acquirer.ownsReceivedFile()) {
                try {
                    Files.deleteIfExists(received);
                } catch (Exception ignored) {
                    // (BROKER) 다음 요청 전 clearStale 이 치운다
                }
            }
        }
    }

    /** 받기 전에 정해지는 건 — 받을 수 없거나(실패) 받을 필요가 없다(건너뜀). */
    private ImageOutcome decideBeforeAcquire(ImageTarget t, InmatePhotoRepository.Mapped cur, boolean force) {
        if (t.docId() == null) {
            return ImageOutcome.fail(t, ImageStage.FILEKEY,
                    "공통파일기본(TB_SMSM_CMFI_BS)에 CMMN_FILE_ID=" + t.imageCmmnFileId() + " 가 없다", 0L);
        }
        // FILEKEY 는 브로커 방식만 필요하다(브로커가 FILEKEY 로 원본을 찾는다). 동기화 방식은 DOC_ID 로 찾는다.
        if (acquirer.requiresFileKey() && (t.fileKey() == null || t.fileKey().isBlank())) {
            return ImageOutcome.fail(t, ImageStage.FILEKEY, "XVARM(ASYSCONTENTELEMENT)에 ELEMENTID=" + t.docId() + " 가 없다", 0L);
        }
        if (cur != null && cur.imageSn() > t.imageSn()) {
            return ImageOutcome.skipped(t, "더 최신 사진(순번 " + cur.imageSn() + ")이 이미 매핑돼 있다");
        }
        // 변경 판단 = (순번, DOC_ID) — FILEKEY 는 XVARM 을 걷어내면 없다. 같은 사진(DOC_ID)이 XVARM 안에서 자리만 옮긴 것은 변경이 아니다.
        if (!force && cur != null && cur.imageSn() == t.imageSn() && Objects.equals(cur.docId(), t.docId())
                && cur.photoPath() != null && Files.isRegularFile(Path.of(cur.photoPath()))) {
            return ImageOutcome.skipped(t, "변경 없음 — 이미 매핑된 최신 사진");
        }
        return null;
    }

    /** 동기화 폴더에서 찾을 키 — DOC_ID · 공통파일 FILE_NM(확장자 · ORIGINAL 규칙의 이름) · 교정번호#순번(같은 DOC_ID 를 두 건이 써도 갈린다) · SAVE_NAME 이름. */
    private static InboundKey photoKey(ImageTarget t) {
        return InboundKey.photo(t.docId(), t.fileName(), t.corrNo(), t.regYmd() == null ? InboundKey.NO_REG_YMD : t.regYmd(),
                t.imageSn(), t.imageCmmnFileId());
    }

    /** 사진 동기화 폴더 — 한 실행 동안의 대조 상태(2-4 · 2-5 · 계획서 2.2 ④ ⑥ · 2.3.1). */
    private final class PhotoSync {
        private final boolean on = acquirer.reconcilesBatch();
        private final WaitPolicy policy;
        /** 첫 대조 때 연다 — 청크마다 같은 것을 넘긴다. */
        private WaitBudget budget;
        /** 첫 대조 때 읽는다. */
        private InboundMissLedger ledger;
        /** 이번 실행에서 이름이 아예 없던 DOC_ID — 며칠째 없는 건 묶기에 쓴다. */
        private final Set<String> missedNow = new LinkedHashSet<>();
        private int reconciles;
        private int expected;
        private int arrived;
        private int failed;
        private int lookedOnce;
        private Duration waited = Duration.ZERO;
        private boolean unreadable;

        PhotoSync(WaitPolicy policy) {
            this.policy = policy;
        }

        /** 이 청크의 받을 건을 폴더와 맞춘다 — 받을 건이 없거나 브로커 방식이면 {@link Reconciled#notUsed()}. */
        Reconciled reconcile(int chunkNo, List<ImageTarget> chunk, Map<String, InmatePhotoRepository.Mapped> known, boolean force,
                             ImageMetrics m) {
            if (!on) {
                return Reconciled.notUsed();
            }
            InboundMissLedger l = ledger();
            List<InboundKey> wait = new ArrayList<>();
            List<InboundKey> once = new ArrayList<>();
            for (ImageTarget t : chunk) {
                if (decideBeforeAcquire(t, known.get(t.corrNo()), force) == null) {
                    (l.contains(t.docId()) ? once : wait).add(photoKey(t));
                }
            }
            if (wait.isEmpty() && once.isEmpty()) {
                return Reconciled.notUsed();
            }
            if (budget == null) {
                budget = acquirer.openBudget(policy);
            }
            long s = ImageMetrics.start();
            Reconciled r;
            try {
                r = acquirer.prepare(InboundKind.PHOTO, wait, once, budget, () -> cancelRequested,
                        (round, exp, arr, next) -> inboundProgress = "청크 " + chunkNo + " · "
                                + ArrivalReconciler.describeRound(InboundKind.PHOTO.label(), round, exp, arr, next));
            } catch (RuntimeException e) {
                log.error("[Image] 사진 동기화 폴더 대조가 깨졌다(예기치 않음) — 이 청크는 건마다 한 번씩 본다 · {}", e.toString(), e);
                return Reconciled.notUsed();
            } finally {
                m.add(ImageStage.INBOUND, s);
            }
            // 장부 — 이름이 아예 없던 건만 적는다. 같은 이름 둘 · 쓰기 안 끝남 · 폴더를 못 읽음 · 중단은 보라미가 안 넣은 것이 아니다
            for (InboundKey k : r.arrived().keySet()) {
                l.arrived(k.docId());
            }
            for (Map.Entry<InboundKey, String> f : r.failed().entrySet()) {
                if (PollingArrivalReconciler.isMissing(f.getValue())) {
                    l.missed(f.getKey().docId());
                    missedNow.add(f.getKey().docId());
                }
            }
            reconciles++;
            expected += r.expectedCount();
            arrived += r.arrived().size();
            failed += r.failed().size();
            lookedOnce += once.size();
            waited = waited.plus(r.waited());
            unreadable |= r.unreadable() != null;
            log.info("[Image]   청크 {} 사진 동기화 폴더 대조({} · 기다릴 {} · 한 번만 볼 {}) — {}", chunkNo, policy, wait.size(),
                    once.size(), r.summary());
            return r;
        }

        private InboundMissLedger ledger() {
            if (ledger == null) {
                ledger = InboundMissLedger.load(Path.of(dirs.work()).resolve(MISS_LEDGER), Clock.system(InboundConfig.KST));
            }
            return ledger;
        }

        /** 배치 끝 — 장부를 쓰고, 며칠째 없는 건을 한 줄로 묶고, 끝난 DOC_ID 의 동기화 파일을 지운다(2-5). */
        String finish(List<ImageTarget> targets, List<ImageOutcome> outcomes, boolean wholeScope) {
            if (!on) {
                return null;
            }
            String ledgerNote = "";
            if (ledger != null) {
                int pruned = ledger.prune(Math.max(LEDGER_KEEP_MIN_DAYS, voiceProps.inbound().retentionDays()));
                List<InboundMissLedger.Entry> chronic = ledger.streaks(missedNow, REPEAT_MISS_DAYS);
                if (!chronic.isEmpty()) {
                    // T4 에는 건마다 남는다(정합성) — 같은 건이 매일 쌓이는 것을 로그 한 줄로 묶는다. DOC_ID 목록은 장부 파일에 있다
                    log.warn("[Image] 동기화 폴더에 {}일 이상 연속으로 없는 사진 {}건(가장 긴 {}일) — 기다리지 않고 한 번만 본 뒤 실패로 남긴다 · "
                                    + "보라미 동기화 범위(Q-f) 확인 · 목록 {}", REPEAT_MISS_DAYS, chronic.size(),
                            chronic.stream().mapToInt(InboundMissLedger.Entry::days).max().orElse(0), slash(ledger.file()));
                }
                ledger.save();
                ledgerNote = " · 미도착 장부 " + ledger.size() + "건" + (pruned > 0 ? "(오래된 " + pruned + "건 정리)" : "")
                        + (chronic.isEmpty() ? "" : " · " + REPEAT_MISS_DAYS + "일 이상 연속 " + chronic.size() + "건");
            }
            List<InboundKey> done = wholeScope ? doneKeys(targets, outcomes) : List.of();
            if (!wholeScope) {
                log.info("[Image] 동기화 파일 — 일부 대상만 본 실행(수용자 지정 · 상한 · 중단 · 조회 실패)이라 끝난 건을 지우지 않는다"
                        + " · 보관 기간 청소가 치운다");
            }
            InboundCleaner.Report cleaned = acquirer.cleanUp(InboundKind.PHOTO, done);
            String head = reconciles == 0 ? "대조 안 함(받을 건 없음)"
                    : "대조 " + reconciles + "회(청크) · 기대 " + expected + " · 도착 " + arrived + " · 못 받음 " + failed
                    + (lookedOnce > 0 ? "(한 번만 본 " + lookedOnce + "건 포함)" : "") + " · " + WaitBudget.human(waited)
                    + (unreadable ? " · 폴더를 읽지 못함" : "");
            String line = head + ledgerNote + (wholeScope ? " · 끝난 사진 " + done.size() + "건" : " · 끝난 건 안 지움(일부만 본 실행)")
                    + " · " + cleaned.summary();
            log.info("[Image] 동기화 폴더({}) — {}", policy, line);
            return line;
        }
    }

    /** 지워도 되는 사진 — 이 실행에서 그 이름(DOC_ID 규칙이면 DOC_ID)을 쓰는 건이 모두 성공 · 변경 없음 · 더 최신 사진일 때만. */
    private List<InboundKey> doneKeys(List<ImageTarget> targets, List<ImageOutcome> outcomes) {
        VoiceProperties.InboundNaming naming = voiceProps.inbound().naming();
        Map<String, Boolean> ok = new LinkedHashMap<>();
        Map<String, InboundKey> keyOf = new HashMap<>();
        for (int i = 0; i < outcomes.size() && i < targets.size(); i++) {
            InboundKey k = photoKey(targets.get(i));
            String name = k.searchable(naming) ? k.lookupName(naming) : null;
            if (name == null) {
                continue;
            }
            ImageOutcome o = outcomes.get(i);
            boolean good = o.isSuccess() || ("SKIPPED".equals(o.status()) && !CANCELED.equals(o.errMsg()));
            ok.merge(name, good, Boolean::logicalAnd);
            keyOf.putIfAbsent(name, k);
        }
        List<InboundKey> out = new ArrayList<>();
        ok.forEach((name, good) -> {
            if (good) {
                out.add(keyOf.get(name));
            }
        });
        return out;
    }

    private void traceFailure(ImageStage step, String title, String reason) {
        ImageTrace.Step at = step == ImageStage.ACQUIRE || step == ImageStage.DECRYPT ? ImageTrace.Step.RECEIVE
                : step == ImageStage.FILEKEY ? ImageTrace.Step.FILEKEY : ImageTrace.Step.MAP;
        trace.add(at, "[" + step.name() + "] " + title, "CODE", "# 단계 " + step.name() + " 에서 예외", reason);
    }

    private static String slash(Path p) {
        return p.toString().replace('\\', '/');
    }

    /** {@code ls -la} 한 줄 모양 — 크기 · 수정 시각 · 경로. */
    private static String lsLine(Path p) {
        try {
            return "-rw-r--r--  " + Files.size(p) + "  " + Files.getLastModifiedTime(p).toInstant()
                    .atZone(java.time.ZoneId.systemDefault()).toLocalDateTime().withNano(0) + "  " + slash(p);
        } catch (Exception e) {
            return "ls: " + slash(p) + ": " + e.getMessage();
        }
    }

    private static String hex(byte[] b, int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(n, b.length); i++) {
            sb.append(i == 0 ? "" : " ").append(String.format("%02x", b[i]));
        }
        return sb.toString();
    }

    private static void injectIf(ImageStage injectAt, ImageStage here) {
        if (injectAt == here) {
            throw new InjectedFailureException(here);
        }
    }

    private void sleep(long ms) throws InterruptedException {
        long until = System.currentTimeMillis() + ms;
        for (long left = ms; left > 0; left = until - System.currentTimeMillis()) {
            if (cancelRequested) {
                throw new IllegalStateException("중단됨 — 가상 처리 지연 중 멈췄습니다");
            }
            Thread.sleep(Math.min(left, 200L));
        }
    }

    private static ImageOutcome await(Future<ImageOutcome> f, ImageTarget t) {
        try {
            return f.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return ImageOutcome.fail(t, ImageStage.ACQUIRE, "InterruptedException: 결과 대기 중 중단됨", 0L);
        } catch (ExecutionException e) {
            Throwable c = e.getCause() == null ? e : e.getCause();
            return ImageOutcome.fail(t, ImageStage.ACQUIRE, c.getClass().getSimpleName() + ": " + shorten(c.getMessage()), 0L);
        }
    }

    private static String rootMessage(Throwable t) {
        Throwable c = t;
        while (c.getCause() != null && c.getCause() != c) {
            c = c.getCause();
        }
        return c == t ? String.valueOf(t.getMessage()) : c.getClass().getSimpleName() + ": " + c.getMessage();
    }

    private static String shorten(String s) {
        if (s == null) {
            return "(사유 없음)";
        }
        return s.length() <= 300 ? s : s.substring(0, 300) + "...";
    }
}
