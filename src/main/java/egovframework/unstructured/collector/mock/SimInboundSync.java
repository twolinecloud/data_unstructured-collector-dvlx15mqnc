package egovframework.unstructured.collector.mock;

import egovframework.unstructured.collector.common.broker.MockXvarmBrokerClient;
import egovframework.unstructured.collector.common.config.BoramiTableNames;
import egovframework.unstructured.collector.common.config.VoiceDirState;
import egovframework.unstructured.collector.common.config.VoiceProperties;
import egovframework.unstructured.collector.common.config.VoiceProperties.InboundNaming;
import egovframework.unstructured.collector.common.inbound.InboundConfig;
import egovframework.unstructured.collector.common.inbound.InboundIndex;
import egovframework.unstructured.collector.common.inbound.InboundKey;
import egovframework.unstructured.collector.common.inbound.InboundKind;
import egovframework.unstructured.collector.common.inbound.InboundLocator;
import egovframework.unstructured.collector.common.inbound.ListingInboundLocator;
import egovframework.unstructured.collector.common.inbound.SourceFileAcquirer;
import egovframework.unstructured.collector.common.model.BatchWindow;
import egovframework.unstructured.collector.common.model.VoiceKind;
import egovframework.unstructured.collector.common.model.VoiceTarget;
import egovframework.unstructured.collector.image.config.ImageProperties;
import egovframework.unstructured.collector.voice.batch.IdempotencyGuard;
import egovframework.unstructured.collector.voice.source.BoramiSourceClient;
import jakarta.annotation.PreDestroy;
import lombok.extern.log4j.Log4j2;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * <b>보라미 동기화 흉내</b> — 시뮬레이션 · 더미 데이터에 맞춰 동기화 폴더에 파일을 넣는다(XVARM 제거 2-7 · 개발계 · 로컬 전용).
 *
 * <p>동기화 방식({@code voice.acquire.mode=SYNCED})에서는 보라미 배치가 접견 녹음 · 수용자 사진을 전용 폴더에 미리 넣어 주고,
 * 우리는 DB 조회 결과(DOC_ID)로 폴더를 대조해 집는다. 시뮬레이터 · 더미 데이터는 보라미가 모르는 가상 행이라 아무도 파일을 넣어
 * 주지 않는다 — 그대로 돌리면 전건 '동기화 폴더에 파일이 없다'로 끝난다. 그래서 보라미가 할 일을 여기서 흉내 낸다.</p>
 *
 * <ul>
 *   <li><b>언제</b>: 데이터를 만든 직후 자동({@link SimSeededEvent} · {@code voice.sim.inbound-sync-auto=true} 기본) ·
 *       화면 [보라미 동기화 흉내] ({@code POST /api/v1/mock/inbound-sync})</li>
 *   <li><b>누구 것</b>: 가상 행만 — 접견 키 {@code SIM-MEET-} · {@code DMY-MEET-} · 사진 교정번호 {@code SIMIMG} · {@code DMYIMG}.
 *       개발계 보라미가 실제로 넣을 파일 자리에 가짜를 만들지 않는다</li>
 *   <li><b>무엇을</b>: 이름 규칙대로({@code {DOC_ID}.{확장자}} · ORIGINAL 이면 원본명). 같은 이름이 이미 있으면 그 자리에 덮어쓰고
 *       (같은 DOC_ID 를 다시 만든 시드 — 지난 파일이 남아 있으면 해시가 어긋난다), 없으면 오늘 날짜 폴더(KST · 날짜 폴더를 안 쓰면 루트)에.
 *       본문은 브로커 Mock 과 같은 더미(접견 무음 WAV · 사진 교정번호 샘플)라 SIM 검증 · 복호화가 그대로 통한다.
 *       이미 처리된 접견은 넣지 않는다(배치도 받지 않는다)</li>
 *   <li><b>쓰는 법</b>: 임시 이름(점으로 시작 · {@code .part})으로 쓰고 바꿔 끼운다 — 대조가 반쯤 쓴 파일을 보지 않게</li>
 *   <li><b>장애 흉내</b>({@link Faults}): 없음 · 크기 0 · 쓰는 중 이름 · 같은 이름 둘 — 종류마다 앞에서부터 차례로 고른다.
 *       {@code fixAfterSec} 이 있으면 그 시간 뒤에 바로잡는다(늦은 도착 · 쓰기 끝남) — 대조가 예산 안에서 다시 보는지 확인한다</li>
 * </ul>
 *
 * <p>결과 · 상태에는 건수만 싣는다(DOC_ID · 파일 이름 없이 — 폴더 상태 {@code InboundFolderStatus} 와 같은 원칙).</p>
 */
@Log4j2
@Component
@Profile({"dev", "local"})
public class SimInboundSync {

    /** 종류마다 한 번에 넣는 최대 건수 — 요청 상한이 이보다 커도 여기서 자른다. */
    static final int HARD_LIMIT = 5000;
    /** 바로잡기 최대 지연(초) — 대조 예산(기본 30분) 안팎을 다 시험할 수 있게. */
    static final int MAX_FIX_SEC = 3600;
    /** 접견 대상 한 페이지 — 배치의 조회와 같은 페이지 방식(앞쪽 처리된 건이 상한을 채워도 뒤쪽을 본다). */
    private static final int PAGE = 500;
    private static final int MAX_PAGES = 200;
    private static final DateTimeFormatter YMD = DateTimeFormatter.BASIC_ISO_DATE;

    private final VoiceProperties props;
    private final SourceFileAcquirer acquirer;
    private final BoramiSourceClient source;
    private final IdempotencyGuard idempotency;
    private final MockXvarmBrokerClient bodies;
    private final BoramiTableNames tables;
    private final ImageProperties imageProps;
    private final JdbcTemplate jdbc;
    private final boolean auto;
    private final Clock clock;
    private final InboundLocator locator;

    private final ReentrantLock lock = new ReentrantLock();
    /** 흉내 회차 — 새 흉내가 시작되면 지난 회차가 걸어 둔 바로잡기는 하지 않는다. */
    private final AtomicLong generation = new AtomicLong();
    private final AtomicInteger pendingFixes = new AtomicInteger();
    private volatile ScheduledExecutorService fixer;
    private volatile Map<String, Object> lastRun;

    public SimInboundSync(VoiceProperties props, VoiceDirState dirs, SourceFileAcquirer acquirer, BoramiSourceClient source,
                          IdempotencyGuard idempotency, MockXvarmBrokerClient bodies, BoramiTableNames tables,
                          ImageProperties imageProps, JdbcTemplate jdbc,
                          @Value("${voice.sim.inbound-sync-auto:true}") boolean auto) {
        this.props = props;
        this.acquirer = acquirer;
        this.source = source;
        this.idempotency = idempotency;
        this.bodies = bodies;
        this.tables = tables;
        this.imageProps = imageProps;
        this.jdbc = jdbc;
        this.auto = auto;
        this.clock = Clock.system(InboundConfig.KST);
        this.locator = ListingInboundLocator.of(dirs, props, clock);
    }

    /**
     * 흉내 요청.
     *
     * @param kinds       넣을 종류 — 비우면 접견 · 사진 둘 다
     * @param from        접견 구간(포함) — 비우면 {@code days} 일 전 00:00
     * @param to          접견 구간(제외) — 비우면 지금 + 1분
     * @param days        {@code from} 이 없을 때 며칠 전 00:00 부터(0~31 · 기본 1 = 어제 00:00)
     * @param limit       종류마다 최대 건수(1~{@value #HARD_LIMIT} · 기본 {@code voice.batch.max-files-per-run})
     * @param target      용도 — 시뮬레이터(접견 {@code SIM-MEET-} · 사진 {@code SIMIMG}) · 대시보드({@code DMY-MEET-} · {@code DMYIMG}). 비우면 둘 다
     * @param faults      장애 흉내 — 비우면 없음
     */
    public record Request(Set<InboundKind> kinds, LocalDateTime from, LocalDateTime to, Integer days, Integer limit,
                          DummyTarget target, Faults faults) {

        public static Request all() {
            return new Request(null, null, null, null, null, null, null);
        }
    }

    /**
     * 장애 흉내 — 종류마다 대상 앞에서부터 차례로 고른다(한 건에 하나만): 없음 → 크기 0 → 쓰는 중 이름 → 같은 이름 둘.
     *
     * @param missing     넣지 않는다(같은 이름이 남아 있으면 치운다) → '동기화 폴더에 파일이 없다'(예산 끝까지 기다린 뒤)
     * @param zeroByte    크기 0 으로 둔다 → '쓰기 안 끝남'(예산 끝까지)
     * @param tempName    쓰는 중 이름({@code 이름.part})으로 둔다 → 대조는 없는 것으로 본다
     * @param ambiguous   같은 폴더에 같은 이름(확장자만 다름)을 하나 더 → '같은 이름 둘 이상'(기다리지 않는다 · DOC_ID 규칙만)
     * @param fixAfterSec 이 시간(초) 뒤에 바로잡는다 — 없음 → 넣기(늦은 도착) · 크기 0 → 채우기 · 쓰는 중 → 이름 바꾸기.
     *                    0 · 비움 = 그대로 둔다. 같은 이름 둘은 바로잡지 않는다(대조가 기다리지 않는다)
     */
    public record Faults(Integer missing, Integer zeroByte, Integer tempName, Integer ambiguous, Integer fixAfterSec) {

        public static Faults none() {
            return new Faults(0, 0, 0, 0, 0);
        }

        static Faults normalize(Faults f) {
            if (f == null) {
                return none();
            }
            return new Faults(nonNeg(f.missing), nonNeg(f.zeroByte), nonNeg(f.tempName), nonNeg(f.ambiguous),
                    Math.min(MAX_FIX_SEC, nonNeg(f.fixAfterSec)));
        }

        /** {@code i} 번째 대상(0부터)의 장애. */
        Fault pick(int i) {
            int edge = missing;
            if (i < edge) {
                return Fault.MISSING;
            }
            edge += zeroByte;
            if (i < edge) {
                return Fault.ZERO_BYTE;
            }
            edge += tempName;
            if (i < edge) {
                return Fault.TEMP_NAME;
            }
            edge += ambiguous;
            return i < edge ? Fault.AMBIGUOUS : Fault.NONE;
        }

        boolean any() {
            return missing + zeroByte + tempName + ambiguous > 0;
        }

        private static int nonNeg(Integer v) {
            return v == null ? 0 : Math.max(0, v);
        }
    }

    enum Fault { NONE, MISSING, ZERO_BYTE, TEMP_NAME, AMBIGUOUS }

    /** 로그 · 화면에 쓰는 장애 이름. */
    static final Map<String, String> FAULT_LABEL = Map.of(
            "MISSING", "없음", "ZERO_BYTE", "크기 0", "TEMP_NAME", "쓰는 중 이름", "AMBIGUOUS", "같은 이름 둘");

    /** 넣지 않은 이유 — 한 줄 요약에 이 순서로 붙인다. 다른 용도 행(otherOwner)은 세지 않는다. */
    static final List<Map.Entry<String, String>> SKIP_LABEL = List.of(
            Map.entry("processed", "이미 처리"), Map.entry("noName", "DOC_ID 없음"), Map.entry("overLimit", "상한 넘음"));

    /** 넣을 한 건 — 키 · 이름 · 본문(넣을 때 만든다). */
    private record Item(InboundKey key, String name, Supplier<byte[]> body) {}

    /** 쓰기 한 번을 바로잡기로 미룰 때. */
    @FunctionalInterface
    private interface IoJob {
        void run() throws IOException;
    }

    /** 데이터를 만든 직후 — 동기화 방식이고 자동이 켜져 있을 때만. 깨져도 데이터 생성은 그대로 끝난다. */
    @EventListener
    public void onSeeded(SimSeededEvent e) {
        if (!auto || !acquirer.reconcilesBatch()) {
            return;
        }
        try {
            sync(new Request(e.kinds(), e.from(), e.to(), null, null, e.target(), null), "AUTO:" + e.source());
        } catch (RuntimeException ex) {
            log.warn("[SimInbound] 자동 동기화 흉내 실패(데이터 생성은 그대로 · 화면에서 다시 할 수 있다) — {} · {}", e.source(), ex.toString());
        }
    }

    /**
     * 흉내 낸다 — 종류마다 대상을 고르고 동기화 폴더에 넣는다.
     *
     * @param trigger 누가 불렀나(로그 · 상태) — {@code MANUAL} · {@code AUTO:SIM_SEED} …
     * @throws IllegalArgumentException 구간이 비었다
     */
    public Map<String, Object> sync(Request req, String trigger) {
        Request r = req == null ? Request.all() : req;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("trigger", trigger);
        out.put("mode", acquirer.mode());
        out.put("used", acquirer.reconcilesBatch());
        if (!acquirer.reconcilesBatch()) {
            out.put("note", "브로커 방식 — 동기화 폴더를 쓰지 않아 흉내 낼 것이 없다(voice.acquire.mode=BROKER)");
            return out;
        }
        Set<InboundKind> kinds = r.kinds() == null || r.kinds().isEmpty()
                ? EnumSet.allOf(InboundKind.class) : EnumSet.copyOf(r.kinds());
        int limit = Math.max(1, Math.min(HARD_LIMIT, r.limit() == null ? props.batch().maxFilesPerRun() : r.limit()));
        Faults faults = Faults.normalize(r.faults());
        LocalDateTime now = LocalDateTime.now(clock).withNano(0);
        int days = r.days() == null ? 1 : Math.max(0, Math.min(31, r.days()));
        LocalDateTime from = r.from() != null ? r.from() : now.toLocalDate().minusDays(days).atStartOfDay();
        LocalDateTime to = r.to() != null ? r.to() : now.plusMinutes(1);
        if (!from.isBefore(to)) {
            throw new IllegalArgumentException("접견 구간이 비었다: " + from + " ~ " + to);
        }
        List<DummyTarget> owners = r.target() == null ? List.of(DummyTarget.values()) : List.of(r.target());

        boolean locked;
        try {
            locked = lock.tryLock(30, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            locked = false;
        }
        if (!locked) {
            out.put("busy", true);
            out.put("note", "다른 동기화 흉내가 돌고 있다 — 끝난 뒤 다시");
            return out;
        }
        long t0 = System.currentTimeMillis();
        try {
            long gen = generation.incrementAndGet();
            out.put("naming", props.inbound().naming().name());
            out.put("target", r.target() == null ? "ALL" : r.target().name());
            out.put("faults", faults);
            if (kinds.contains(InboundKind.MEET)) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("window", from + " ~ " + to);
                List<Item> items = meetItems(BatchWindow.manual(from, to), owners, limit, m);
                out.put("meet", place(InboundKind.MEET, items, faults, gen, m));
            }
            if (kinds.contains(InboundKind.PHOTO)) {
                Map<String, Object> m = new LinkedHashMap<>();
                List<String> prefixes = owners.stream().map(DummyTarget::imagePrefix).toList();
                m.put("prefixes", prefixes);
                List<Item> items = photoItems(prefixes, limit, m);
                out.put("photo", place(InboundKind.PHOTO, items, faults, gen, m));
            }
            out.put("at", now.toString());
            out.put("tookMs", System.currentTimeMillis() - t0);
            out.put("pendingFixes", pendingFixes.get());
            out.put("line", line(out));
            lastRun = java.util.Collections.unmodifiableMap(withoutNulls(out));
            log.info("[SimInbound] 보라미 동기화 흉내({}) — {}", trigger, out.get("line"));
            return out;
        } finally {
            lock.unlock();
        }
    }

    /** 상태 — 모드 · 자동 여부 · 마지막 흉내 · 바로잡기 대기. */
    public Map<String, Object> status() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("mode", acquirer.mode());
        m.put("used", acquirer.reconcilesBatch());
        m.put("auto", auto);
        m.put("naming", props.inbound().naming().name());
        m.put("dateSubdir", props.inbound().dateSubdir());
        m.put("busy", lock.isLocked());
        m.put("pendingFixes", pendingFixes.get());
        m.put("lastRun", lastRun);
        return m;
    }

    /**
     * 지운 가상 행의 동기화 파일을 치운다 — 더미 보존 기간 정리 · 초기화가 부른다.
     *
     * <p>행만 지우면 흉내가 넣어 둔 파일이 대상 밖 파일로 남고, 배치 끝 정리(대상 건만)와 보관 기간 청소(7일)를 기다려야 한다.
     * 가상 건만({@link #synthetic}) · 지금 이름 규칙으로 찾는다 · 날짜 폴더 어디에 있든 이름이 같으면 지운다.
     * 모드와 상관없이 폴더가 있으면 본다(브로커 방식으로 되돌린 뒤 남은 파일도 치운다).</p>
     *
     * @param keys 지운 행의 파일 키 — 가상 건이 아니면 건너뛴다
     * @return 종류별 지운 파일 수({@code meet} · {@code photo}) · 실패면 {@code error}
     */
    public Map<String, Object> removePlaced(Collection<InboundKey> keys) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (keys == null || keys.isEmpty()) {
            return out;
        }
        InboundNaming naming = props.inbound().naming();
        boolean locked;
        try {
            locked = lock.tryLock(30, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            locked = false;
        }
        if (!locked) {
            out.put("error", "다른 동기화 흉내가 돌고 있다 — 파일은 보관 기간 청소가 치운다");
            return out;
        }
        try {
            for (InboundKind kind : InboundKind.values()) {
                List<InboundKey> mine = keys.stream().filter(k -> k != null && k.kind() == kind && synthetic(k)).toList();
                if (mine.isEmpty()) {
                    continue;
                }
                String label = kind.name().toLowerCase(Locale.ROOT);
                try {
                    if (!Files.isDirectory(locator.root(kind))) {
                        out.put(label, 0);
                        continue;
                    }
                    InboundIndex index = locator.snapshot(kind);
                    int removed = 0;
                    for (InboundKey k : mine) {
                        for (InboundIndex.Entry e : index.named(k, naming)) {
                            if (Files.deleteIfExists(e.path())) {
                                removed++;
                            }
                        }
                    }
                    out.put(label, removed);
                } catch (IOException | RuntimeException e) {
                    out.put(label + "Error", e.getMessage());
                    log.warn("[SimInbound] 지운 가상 행의 동기화 파일 정리 실패 — {} · {}", kind, e.toString());
                }
            }
        } finally {
            lock.unlock();
        }
        return out;
    }

    /** 가상 건인가 — 건 키(접견 {@code SIM-MEET-} · {@code DMY-MEET-} · 사진 교정번호 {@code SIMIMG} · {@code DMYIMG})로 본다. */
    static boolean synthetic(InboundKey k) {
        String biz = k.bizKey();
        if (biz == null) {
            return false;
        }
        for (DummyTarget t : DummyTarget.values()) {
            if (k.kind() == InboundKind.MEET ? biz.startsWith(t.prefix() + "-MEET-") : biz.startsWith(t.imagePrefix())) {
                return true;
            }
        }
        return false;
    }

    @PreDestroy
    void stop() {
        ScheduledExecutorService f = fixer;
        if (f != null) {
            f.shutdownNow();
        }
    }

    // ── 대상 ─────────────────────────────────────────────────────────────

    /** 접견 — 배치와 같은 조회(특이수용자 → 녹취 → 공통파일)를 페이지로. 가상 키 · 미처리 · 이름 있는 건만. */
    private List<Item> meetItems(BatchWindow window, List<DummyTarget> owners, int limit, Map<String, Object> m) {
        InboundNaming naming = props.inbound().naming();
        Predicate<VoiceTarget> processed = idempotency.snapshot();
        List<String> codes = props.batch().speclMngSeCd();
        List<Item> items = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int found = 0;
        int notSynthetic = 0;
        int done = 0;
        int noName = 0;
        int over = 0;
        for (int page = 0; page < MAX_PAGES; page++) {
            List<VoiceTarget> rows = source.findMeetTargets(window, codes, PAGE, page * PAGE);
            for (VoiceTarget t : rows) {
                if (t.kind() != VoiceKind.MEET || !seen.add(t.idempotencyKey())) {
                    continue;
                }
                found++;
                if (owners.stream().noneMatch(o -> o.ownsKey(t.idempotencyKey()))) {
                    notSynthetic++;
                    continue;
                }
                if (processed.test(t)) {
                    done++;
                    continue;
                }
                InboundKey key = InboundKey.meet(t);
                String name = key.placedName(naming, "wav");
                if (name == null) {
                    noName++;
                    continue;
                }
                if (items.size() >= limit) {
                    over++;
                    continue;
                }
                items.add(new Item(key, name, () -> bodies.meetBody(t)));
            }
            if (rows.size() < PAGE) {
                break;
            }
        }
        m.put("found", found);
        m.put("targets", items.size());
        m.put("skipped", counts("otherOwner", notSynthetic, "processed", done, "noName", noName, "overLimit", over));
        return items;
    }

    /**
     * 사진 — 수용자별 최신({@code IMAGE_SE_CD} 중 순번 최대) 한 장의 공통파일. 가상 접두만.
     *
     * <p>배치의 조회({@code ImageSourceService})를 부르지 않는다 — 그 조회는 화면 '실행 기록'에 줄을 남긴다. 가상 행만 보므로
     * 현재 수용자 조건(수용자기본)도 필요 없다(가상 교정번호는 수용자기본에 없다).</p>
     */
    private List<Item> photoItems(List<String> prefixes, int limit, Map<String, Object> m) {
        InboundNaming naming = props.inbound().naming();
        String encYes = props.source().flag().encrypted();
        String sql = "SELECT B.CORR_NO, B.IMAGE_SN, C.DOC_ID, C.FILE_NM, C.CMMN_FILE_ENC_YN"
                + "  FROM " + tables.irimBsifDs() + " B"
                + "  LEFT JOIN " + tables.smsmCmfiBs() + " C ON C.CMMN_FILE_ID = B.IMAGE_CMMN_FILE_ID"
                + " WHERE B.IMAGE_SE_CD = ? AND B.CORR_NO LIKE ?"
                + " ORDER BY B.CORR_NO, B.IMAGE_SN DESC";
        List<Item> items = new ArrayList<>();
        int[] found = {0};
        int[] noName = {0};
        int[] over = {0};
        for (String prefix : prefixes) {
            Set<String> seen = new HashSet<>();
            jdbc.query(sql, rs -> {
                String corr = rs.getString("CORR_NO");
                if (!seen.add(corr)) {
                    return;   // 순번이 더 낮은 사진 — 배치는 최신 한 장만 받는다
                }
                found[0]++;
                String encYn = rs.getString("CMMN_FILE_ENC_YN");
                boolean encrypted = encYn == null || encYn.isBlank() || encYes.equalsIgnoreCase(encYn.trim());
                InboundKey key = InboundKey.photo(rs.getString("DOC_ID"), rs.getString("FILE_NM"),
                        corr + "#" + rs.getInt("IMAGE_SN"));
                String name = key.placedName(naming, "jpg");
                if (name == null) {
                    noName[0]++;
                } else if (items.size() >= limit) {
                    over[0]++;
                } else {
                    items.add(new Item(key, name, () -> bodies.photoBody(corr, encrypted)));
                }
            }, imageProps.imageSeCd(), prefix + "%");
        }
        m.put("found", found[0]);
        m.put("targets", items.size());
        m.put("skipped", counts("noName", noName[0], "overLimit", over[0]));
        return items;
    }

    // ── 넣기 ─────────────────────────────────────────────────────────────

    private Map<String, Object> place(InboundKind kind, List<Item> items, Faults faults, long gen, Map<String, Object> m) {
        InboundNaming naming = props.inbound().naming();
        Path root = locator.root(kind);
        m.put("folder", root.toString().replace('\\', '/'));
        InboundIndex index;
        try {
            Files.createDirectories(root);
            index = locator.snapshot(kind);
        } catch (IOException | RuntimeException e) {
            m.put("error", "동기화 폴더를 읽을 수 없다 — " + e.getMessage());
            return m;
        }
        Path todayDir = props.inbound().dateSubdir() ? root.resolve(LocalDate.now(clock).format(YMD)) : root;
        int placed = 0;
        int overwritten = 0;
        int tidied = 0;
        int failed = 0;
        Map<Fault, Integer> made = new LinkedHashMap<>();
        int scheduled = 0;
        int ambiguousUnsupported = 0;
        for (int i = 0; i < items.size(); i++) {
            Item it = items.get(i);
            Fault fault = faults.pick(i);
            if (fault == Fault.AMBIGUOUS && naming != InboundNaming.DOC_ID) {
                fault = Fault.NONE;   // ORIGINAL 은 이름 전체로 찾는다 — 같은 폴더에 같은 이름 둘을 만들 수 없다
                ambiguousUnsupported++;
            }
            List<InboundIndex.Entry> existing = index.named(it.key(), naming);
            // 덮어쓸 자리 — 기대 이름과 같은 파일이 있으면 그것(지난 '같은 이름 둘'의 다른 확장자가 남지 않게), 없으면 가장 최근 것
            InboundIndex.Entry newest = existing.stream().filter(e -> e.name().equalsIgnoreCase(it.name()))
                    .max(Comparator.comparing(InboundIndex.Entry::modified))
                    .or(() -> existing.stream().max(Comparator.comparing(InboundIndex.Entry::modified)))
                    .orElse(null);
            Path target = newest != null ? newest.path() : todayDir.resolve(it.name());
            try {
                // 같은 폴더의 같은 이름(지난 '같은 이름 둘' 흉내 · 확장자 다른 것)은 치운다 — 남기면 다음 대조가 모호로 끝난다.
                //   다른 날짜 폴더의 사본은 둔다(대조가 최신을 고르고 · 성공하면 같이 지운다). '없음' · '쓰는 중'이면 전부 치운다(사본이 남으면 찾아진다)
                boolean clearAll = fault == Fault.MISSING || fault == Fault.TEMP_NAME;
                for (InboundIndex.Entry e : existing) {
                    boolean sameDir = e.path().getParent().equals(target.getParent());
                    if (!e.path().equals(target) && (sameDir || clearAll)) {
                        Files.deleteIfExists(e.path());
                        tidied++;
                    }
                }
                byte[] body = it.body().get();
                switch (fault) {
                    case NONE -> writeAtomic(target, body);
                    case MISSING -> {
                        Files.deleteIfExists(target);
                        if (faults.fixAfterSec() > 0) {
                            later(gen, faults.fixAfterSec(), () -> writeAtomic(target, body));
                            scheduled++;
                        }
                    }
                    case ZERO_BYTE -> {
                        writeAtomic(target, new byte[0]);
                        if (faults.fixAfterSec() > 0) {
                            later(gen, faults.fixAfterSec(), () -> writeAtomic(target, body));
                            scheduled++;
                        }
                    }
                    case TEMP_NAME -> {
                        Files.deleteIfExists(target);
                        Path part = target.resolveSibling(target.getFileName() + ".part");
                        writeAtomic(part, body);
                        if (faults.fixAfterSec() > 0) {
                            later(gen, faults.fixAfterSec(), () -> moveReplacing(part, target));
                            scheduled++;
                        }
                    }
                    case AMBIGUOUS -> {
                        writeAtomic(target, body);
                        // 같은 stem · 다른 확장자 — 대조는 확장자를 뺀 이름으로 찾는다
                        String dup = "dat".equals(extOf(target)) ? "bin" : "dat";
                        writeAtomic(target.resolveSibling(it.key().docId().trim() + "." + dup), body);
                    }
                }
                if (fault != Fault.NONE) {
                    made.merge(fault, 1, Integer::sum);
                } else if (newest != null) {
                    overwritten++;
                } else {
                    placed++;
                }
            } catch (IOException | RuntimeException e) {
                failed++;
                log.warn("[SimInbound:{}] 넣지 못했다 — {} ({})", kind, it.key().expectedLabel(naming), e.toString());
            }
        }
        m.put("placed", placed);
        m.put("overwritten", overwritten);
        m.put("tidied", tidied);
        Map<String, Object> f = new LinkedHashMap<>();
        made.forEach((k, v) -> f.put(k.name(), v));
        if (!f.isEmpty()) {
            m.put("faultsMade", f);
        }
        if (scheduled > 0) {
            m.put("fixScheduled", scheduled);
            m.put("fixAfterSec", faults.fixAfterSec());
        }
        if (ambiguousUnsupported > 0) {
            m.put("ambiguousUnsupported", ambiguousUnsupported);
        }
        if (failed > 0) {
            m.put("failed", failed);
        }
        return m;
    }

    /** 바로잡기를 미룬다 — 그 사이 새 흉내가 시작됐으면 하지 않는다. 흉내와 같은 잠금 안에서 돈다. */
    private void later(long gen, int sec, IoJob job) {
        pendingFixes.incrementAndGet();
        fixer().schedule(() -> {
            boolean locked = false;
            try {
                locked = lock.tryLock(60, TimeUnit.SECONDS);
                if (!locked || generation.get() != gen) {
                    log.info("[SimInbound] 바로잡기 건너뜀 — {}", locked ? "새 흉내가 시작됐다" : "흉내가 오래 돌고 있다");
                    return;
                }
                job.run();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (IOException | RuntimeException e) {
                log.warn("[SimInbound] 바로잡기 실패 — {}", e.toString());
            } finally {
                if (locked) {
                    lock.unlock();
                }
                pendingFixes.decrementAndGet();
            }
        }, sec, TimeUnit.SECONDS);
    }

    private ScheduledExecutorService fixer() {
        ScheduledExecutorService f = fixer;
        if (f == null) {
            synchronized (this) {
                f = fixer;
                if (f == null) {
                    f = Executors.newSingleThreadScheduledExecutor(r -> {
                        Thread t = new Thread(r, "sim-inbound-fix");
                        t.setDaemon(true);
                        return t;
                    });
                    fixer = f;
                }
            }
        }
        return f;
    }

    /** 임시 이름(점으로 시작 · .part — 대조가 보지 않는다)에 쓰고 바꿔 끼운다. */
    static void writeAtomic(Path file, byte[] body) throws IOException {
        Files.createDirectories(file.getParent());
        Path tmp = file.resolveSibling("." + file.getFileName() + "." + UUID.randomUUID().toString().substring(0, 8) + ".part");
        try {
            Files.write(tmp, body);
            moveReplacing(tmp, file);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static void moveReplacing(Path from, Path to) throws IOException {
        try {
            Files.move(from, to, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(from, to, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static String extOf(Path p) {
        String n = p.getFileName().toString();
        int dot = n.lastIndexOf('.');
        return dot > 0 && dot < n.length() - 1 ? n.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
    }

    // ── 표시 ─────────────────────────────────────────────────────────────

    /** 한 줄 요약 — '접견 넣음 3 · 덮어씀 1 · 장애 1 / 사진 넣음 5'. */
    @SuppressWarnings("unchecked")
    static String line(Map<String, Object> out) {
        StringBuilder sb = new StringBuilder();
        for (String k : List.of("meet", "photo")) {
            Object v = out.get(k);
            if (!(v instanceof Map<?, ?> raw)) {
                continue;
            }
            Map<String, Object> m = (Map<String, Object>) raw;
            if (!sb.isEmpty()) {
                sb.append(" / ");
            }
            sb.append("meet".equals(k) ? "접견 " : "사진 ");
            if (m.get("error") != null) {
                sb.append(m.get("error"));
                continue;
            }
            sb.append("대상 ").append(m.getOrDefault("targets", 0))
                    .append(" · 넣음 ").append(m.getOrDefault("placed", 0))
                    .append(" · 덮어씀 ").append(m.getOrDefault("overwritten", 0));
            // 왜 안 넣었나 — 대상 0 만 보이면 이유를 모른다(이미 처리된 접견은 넣지 않는다). 다른 용도 행은 세지 않는다
            if (m.get("skipped") instanceof Map<?, ?> sk) {
                for (Map.Entry<String, String> e : SKIP_LABEL) {
                    if (sk.get(e.getKey()) instanceof Integer n && n > 0) {
                        sb.append(" · ").append(e.getValue()).append(' ').append(n);
                    }
                }
            }
            if (m.get("tidied") instanceof Integer t && t > 0) {
                sb.append(" · 치움 ").append(t);
            }
            if (m.get("faultsMade") instanceof Map<?, ?> f && !f.isEmpty()) {
                List<String> parts = new ArrayList<>();
                f.forEach((name, n) -> parts.add(FAULT_LABEL.getOrDefault(String.valueOf(name), String.valueOf(name)) + " " + n));
                sb.append(" · 장애 ").append(String.join(" · ", parts));
            }
            if (m.get("fixScheduled") != null) {
                sb.append(" · ").append(m.get("fixAfterSec")).append("초 뒤 바로잡기 ").append(m.get("fixScheduled"));
            }
            if (m.get("failed") != null) {
                sb.append(" · 못 넣음 ").append(m.get("failed"));
            }
        }
        return sb.isEmpty() ? "넣을 종류 없음" : sb.toString();
    }

    private static Map<String, Object> counts(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            if (kv[i + 1] instanceof Integer n && n > 0) {
                m.put((String) kv[i], n);
            }
        }
        return m;
    }

    private static Map<String, Object> withoutNulls(Map<String, Object> m) {
        Map<String, Object> out = new LinkedHashMap<>();
        m.forEach((k, v) -> {
            if (v != null) {
                out.put(k, v);
            }
        });
        return out;
    }
}
