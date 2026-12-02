package egovframework.unstructured.collector.batch;

import com.fasterxml.jackson.databind.JsonNode;
import egovframework.unstructured.collector.batch.schedule.BatchSchedule;
import egovframework.unstructured.collector.batch.schedule.ScheduleTriggers;
import egovframework.unstructured.collector.common.config.TestRunGuard;
import egovframework.unstructured.collector.common.config.VoiceProperties;
import egovframework.unstructured.collector.common.logging.LogCollectorClient;
import egovframework.unstructured.collector.common.transfer.TransmitHoldClient;
import egovframework.unstructured.collector.common.model.BatchWindow;
import egovframework.unstructured.collector.common.model.StepType;
import egovframework.unstructured.collector.image.batch.ImageCollectService;
import egovframework.unstructured.collector.voice.batch.ResumeMode;
import egovframework.unstructured.collector.voice.batch.VoiceBatchResult;
import egovframework.unstructured.collector.voice.batch.VoiceCollectService;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

/** 비정형(UNSTRUCTURED) 오케스트레이터 — admin 연동(스케줄 · 바로 실행 · 긴급 재처리)의 단일 진입점 아래에서 음성·이미지 서비스를 부른다. */
@Log4j2
@Service
@RequiredArgsConstructor
public class UnstructuredBatchService {

    /** 화면에 그대로 보이는 시각 표기 — ISO 의 'T' 를 빼고 분까지만. 사용자가 읽을 값이다. */
    private static final DateTimeFormatter USER_DTM = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    // ── 화면 안내(400 message) — 공백 포함 60자 이내 · 내부 변수 · 실행 ID 없이. 자세한 사유는 UserFacingRejection.detail 로 로그에 ──
    static final String MSG_TO_FUTURE = "종료 시간은 현재 시각 이전으로 선택해 주세요.";
    static final String MSG_TO_FORMAT = "종료 시간 형식이 올바르지 않습니다. 다시 선택해 주세요.";
    static final String MSG_NO_ORIGIN = "재처리할 배치를 선택해 주세요.";
    static final String MSG_ORIGIN_NOT_FOUND = "선택한 배치를 찾을 수 없습니다. 목록을 새로고침해 주세요.";
    static final String MSG_NOT_UNSTRUCTURED_BATCH = "비정형 배치만 재처리할 수 있습니다.";
    static final String MSG_ORIGIN_NO_WINDOW = "선택한 배치에 수집 구간 정보가 없어 재처리할 수 없습니다.";
    static final String MSG_BAD_STEP = "재처리 단계는 수집 · 분석 · 비식별 · 전송 · 저장 중에서 선택해 주세요.";
    static final String MSG_NOT_UNSTRUCTURED = "비정형 데이터 요청만 처리할 수 있습니다.";
    static final String MSG_BAD_BODY = "요청 형식이 올바르지 않습니다. 다시 시도해 주세요.";
    static final String MSG_ALREADY_DONE = "이미 처리가 끝난 배치입니다. 목록을 새로고침해 주세요.";
    static final String MSG_BUSY = "지금 처리 중인 배치입니다. 잠시 후 다시 시도해 주세요.";
    static final String MSG_TEST_BATCH = "시험 배치는 운영 환경에서 다시 처리할 수 없습니다.";
    // ── 하위 장애(503 message) — 같은 규칙. 요청이 틀린 게 아니라 판단 근거를 못 읽었다(DownstreamUnavailableException) ──
    static final String MSG_LOG_UNAVAILABLE = "배치 정보를 불러오지 못했습니다. 잠시 후 다시 시도해 주세요.";
    static final String MSG_CHAIN_UNAVAILABLE = "재처리를 시작하지 못했습니다. 잠시 후 다시 시도해 주세요.";

    /** 긴급 재처리로 다시 열 수 있는 원배치 상태 — 로그 컬렉터 reopen 이 받는 상태와 같다. */
    static final java.util.Set<String> REOPENABLE_STS = java.util.Set.of("FAIL", "PARTIAL", "CANCELED");

    /** 다시 보내야 하는 전송 단계 상태 — 실패 · 부분성공 · 취소(커넥터에 닿기 전이든 뒤든). */
    static final java.util.Set<String> RESEND_STS = java.util.Set.of("FAIL", "PARTIAL", "CANCELED");

    /** 미완료로 보는 전송 단계 상태 — {@link #RESEND_STS} + WAIT(전송 대기 · 수동 확인). */
    static final java.util.Set<String> PENDING_SEND_STS = java.util.Set.of("FAIL", "PARTIAL", "CANCELED", "WAIT");

    /** 워터마크 충돌 안내 — 최근 수집 시점 이후를 고르거나, 과거 구간은 긴급 재처리로. */
    static String watermarkMessage(LocalDateTime watermark) {
        return "최근 수집 시점(" + USER_DTM.format(watermark) + ") 이후의 시간을 선택해 주세요. 과거 구간은 '긴급 재처리'를 이용 바랍니다.";
    }

    /** 관리 화면 데이터 구분(C01). */
    public static final String DATA_TYPE = "UNSTRUCTURED";

    private final VoiceCollectService voice;
    private final ImageCollectService image;
    private final VoiceProperties voiceProps;
    private final LogCollectorClient logCollector;
    private final UnstructuredBatchProperties props;
    private final TransmitHoldClient holds;
    /** 운영 보호 — 운영 프로필에서 시험 배치(TEST_BATCH) 재처리를 거절한다. */
    private final TestRunGuard testRunGuard;

    /** 워터마크가 없을 때(첫 실행) 바로 실행이 되짚는 일수 — {@code /api/v1/voice/batches/on-demand} 와 같은 값. */
    @Value("${voice.batch.catchup-lookback-days:30}")
    private int catchupLookbackDays;

    /** 주기 실행이 자정 직후 거슬러 보는 여유 — 주기 + 이 값(분). 회의(2026-09-11) "앞에서 못 돌린 것까지 다 하고 20분 전" 의 10분. */
    @Value("${voice.batch.periodic-margin-min:10}")
    private int periodicMarginMin = 10;

    /** 실행 계획 — 접수 전에 만들고 검증한다. */
    public record Plan(
            BatchWindow window,    // 훑을 구간
            ResumeMode resume,     // 어느 단계부터 — 스케줄·바로 실행은 {@link ResumeMode#FULL}
            String originExecId,   // 재처리 원배치(보존물을 찾을 배치)
            boolean testRun,       // 시험 이력(TST)으로 남길지 — 시험 배치를 재처리하면 재처리도 시험으로 남긴다
            String triggerBy,      // T1 TRIGGER_BY
            boolean includeImage,  // 음성 뒤에 이미지도 돌릴지
            boolean imageOnly      // 이미지만 다시 돈다 — 원배치가 수용자 이미지 배치인 긴급 재처리
    ) {

        /** 음성 계획 — 이미지 단독 재처리가 아니다. */
        public Plan(BatchWindow window, ResumeMode resume, String originExecId, boolean testRun, String triggerBy,
                    boolean includeImage) {
            this(window, resume, originExecId, testRun, triggerBy, includeImage, false);
        }

        /** 상태·응답에 보일 요약. */
        public Map<String, Object> detail() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("dataTypeCd", DATA_TYPE);
            m.put("window", window.toString());
            m.put("from", window.from().toString());
            m.put("to", window.to().toString());
            m.put("resume", resume.name());
            if (originExecId != null) {
                m.put("originExecId", originExecId);
            }
            m.put("testRun", testRun);
            m.put("includeImage", includeImage);
            if (imageOnly) {
                m.put("imageOnly", true);
            }
            return m;
        }
    }

    // ── 계획 ──────────────────────────────────────────────────────────────

    /** 스케줄 발화 — {@code FIXED_TIME} 은 일배치 창(전날 00:00 ~ 오늘 00:00), {@code INTERVAL_BASED} 는 주기 창(당일 00:00 ~ 지금). */
    public Plan planScheduled(BatchSchedule s, LocalDateTime now) {
        BatchWindow w = BatchSchedule.INTERVAL_BASED.equals(s.execSchedTypeCd())
                ? BatchWindow.periodic(now, periodicLookbackMin(s))
                : BatchWindow.daily(now);
        return new Plan(w, ResumeMode.FULL, null, false, "SCHEDULER", props.batch().includeImage());
    }

    /** 주기 창이 자정 직후 거슬러 보는 분 — max(주기 + 여유, periodic-lag-min). 주기 값이 잘못됐으면 periodic-lag-min. */
    int periodicLookbackMin(BatchSchedule s) {
        int floor = voiceProps.batch().periodicLagMin();
        try {
            long byPeriod = ScheduleTriggers.period(s.schedVal()).toMinutes() + Math.max(0, periodicMarginMin);
            return (int) Math.max(floor, Math.min(byPeriod, Integer.MAX_VALUE));
        } catch (IllegalArgumentException e) {
            return floor;
        }
    }

    /** 바로 실행 — 시작 = 워터마크(로그 컬렉터 T1 의 SUCCESS 배치 {@code MAX(target_to_dtm)}), 끝 = {@code targetToDtm}(없으면 지금-lag). */
    public Plan planRun(LocalDateTime targetToDtm, LocalDateTime now) {
        LocalDateTime to = targetToDtm != null ? targetToDtm : now.minusMinutes(voiceProps.batch().periodicLagMin());
        if (to.isAfter(now)) {
            throw new UserFacingRejection(MSG_TO_FUTURE, "바로 실행 거절 — targetToDtm 이 미래다: " + to + " (now " + now + ")");
        }
        LogCollectorClient.Watermark wm = logCollector.watermark(DATA_TYPE, voiceProps.batch().jobId());
        LocalDateTime from = wm != null ? wm.at() : to.minusDays(Math.max(1, catchupLookbackDays));
        if (!from.isBefore(to)) {
            // 하루 두 번째 바로 실행이 여기 걸린다.
            throw new UserFacingRejection(watermarkMessage(from),
                    "바로 실행 거절 — 수집할 구간이 없다. 워터마크 " + from + (wm == null ? "" : "(" + wm.execId() + ")")
                            + " · targetToDtm " + to + " (" + (from.equals(to) ? "같음" : "워터마크가 더 나중") + ")");
        }
        return new Plan(BatchWindow.manual(from, to), ResumeMode.FULL, null, false, "ADMIN", props.batch().includeImage());
    }

    /** 긴급 재처리 — 원배치(execId)가 훑었던 구간을 그 단계부터 다시 돈다. */
    public Plan planReprocess(String execId, String dataTypeCd, String stepTypeCd) {
        requireUnstructured(dataTypeCd);
        if (execId == null || execId.isBlank()) {
            throw new UserFacingRejection(MSG_NO_ORIGIN, "재처리 거절 — execId 필수(재처리할 원배치 실행 ID)");
        }
        ResumeMode resume = resumeOf(stepTypeCd);
        JsonNode d = planDetail(logCollector, execId.trim(), "재처리");
        JsonNode b = d == null ? null : d.path("batch");
        if (b == null || b.isMissingNode() || b.isNull() || !b.hasNonNull("exec_id")) {
            throw new UserFacingRejection(MSG_ORIGIN_NOT_FOUND, "재처리 거절 — 원배치를 찾을 수 없다: execId=" + execId
                    + (logCollector.isEnabled() ? "" : " (로그 컬렉터 미연동)"));
        }
        String type = b.path("data_type_cd").asText("");
        if (!DATA_TYPE.equals(type)) {
            throw new UserFacingRejection(MSG_NOT_UNSTRUCTURED_BATCH,
                    "재처리 거절 — 비정형 배치가 아니다: execId=" + execId + " data_type_cd=" + type);
        }
        String sts = b.path("exec_sts_cd").asText("");
        if ("RUNNING".equals(sts) || "WAIT".equals(sts)) {
            throw new UnstructuredJobRunner.AlreadyRunningException("BATCH", execId.trim(), MSG_BUSY);
        }
        if (!REOPENABLE_STS.contains(sts)) {
            throw new UserFacingRejection(MSG_ALREADY_DONE,
                    "재처리 거절 — 실패/부분성공/취소 배치가 아니다(다시 열 수 없음): execId=" + execId + " exec_sts_cd=" + sts);
        }
        String send = sendStepStatus(d);
        if ("RUNNING".equals(send)) {
            throw new UnstructuredJobRunner.AlreadyRunningException("SENDING", execId.trim(), MSG_BUSY);
        }
        requireNotTestBatch(b, "재처리");
        boolean testRun = voiceProps.batch().testJobId().equals(b.path("job_id").asText(""));
        boolean image = isImageBatch(b);
        Plan plan;
        if (image) {
            // 수용자 이미지 배치 — 지금까지의 실패 이미지 배치를 같은 ID 로 다시 연다(executeChain · 창은 배치마다 T1 구간)
            LocalDateTime now = LocalDateTime.now().withNano(0);
            plan = new Plan(BatchWindow.manual(now, now.plusSeconds(1)), resume, execId.trim(), testRun,
                    "ADMIN/reprocess:" + execId.trim(), false, true);
        } else {
            LocalDateTime from = dtm(b, "target_from_dtm");
            LocalDateTime to = dtm(b, "target_to_dtm");
            if (from == null || to == null || !from.isBefore(to)) {
                throw new UserFacingRejection(MSG_ORIGIN_NO_WINDOW,
                        "재처리 거절 — 원배치 수집 구간이 없다: execId=" + execId + " target=" + from + " ~ " + to);
            }
            plan = new Plan(BatchWindow.manual(from, to), resume, execId.trim(), testRun,
                    "ADMIN/reprocess:" + execId.trim(), false);
        }
        List<LogCollectorClient.ChainBatch> chain = chainOf(execId.trim(), image);
        if (chain == null) {
            throw new DownstreamUnavailableException(MSG_CHAIN_UNAVAILABLE, "재처리 거절(503) — 재처리 체인(failed-chain)을 읽지 못했다: execId=" + execId
                    + " · 새 실행 ID 로는 돌지 않는다(원배치 reopen 만)");
        }
        if (chain.isEmpty()) {
            throw new UserFacingRejection(MSG_ALREADY_DONE, "재처리 거절 — 재처리 체인이 비었다(그새 처리됨): execId=" + execId);
        }
        return plan;
    }

    /** 계획 단계(긴급 재처리 · 클라우드 전송)의 배치 상세 — 없으면 null(호출 측이 400 "찾을 수 없습니다"), 로그 컬렉터를 못 읽으면 503({@link DownstreamUnavailableException}). */
    static JsonNode planDetail(LogCollectorClient logCollector, String execId, String what) {
        try {
            return logCollector.findBatchDetail(execId);
        } catch (LogCollectorClient.UnavailableException e) {
            throw new DownstreamUnavailableException(MSG_LOG_UNAVAILABLE,
                    what + " 거절(503) — 로그 컬렉터에서 배치를 읽지 못했다: execId=" + execId + " · " + e.getMessage());
        }
    }

    /** 전송(SEND) 단계 상태 — 배치 상세(T1 + T2)의 단계 중 SEND, 여럿이면 마지막 순번. */
    static String sendStepStatus(JsonNode detail) {
        if (detail == null || !detail.path("steps").isArray()) {
            return null;
        }
        String sts = null;
        int seq = Integer.MIN_VALUE;
        for (JsonNode st : detail.path("steps")) {
            if (!"SEND".equals(st.path("step_type_cd").asText(""))) {
                continue;
            }
            int q = st.path("step_seq").asInt(0);
            if (sts == null || q >= seq) {
                sts = st.path("step_sts_cd").asText(null);
                seq = q;
            }
        }
        return sts;
    }

    /** 재처리 체인 — 음성은 미완료 배치 전부(배치 실패/부분성공/취소 또는 전송 실패/부분성공/취소/대기, 로그 컬렉터 {@code failed-chain?basis=PENDING}), 누른 배치 이전(포함) · 오래된 순. */
    List<LogCollectorClient.ChainBatch> chainOf(String execId, boolean image) {
        return image ? logCollector.failedChain(execId, true) : logCollector.pendingChain(execId);
    }

    /** 처리 방식 — 긴급 재처리(보류분 전송 + 실패 건 다시 돌기) · 클라우드 전송(보내기만). */
    enum PendingMode {
        REPROCESS,   // 긴급 재처리 — 보류분 전송 + 실패 건 다시 돌기
        CLOUD_SEND   // 클라우드 전송 — 보내기만
    }

    /** 순차 체인의 음성 배치 한 건 처리 — 긴급 재처리 · 클라우드 전송이 같이 쓴다. */
    String processPending(String id, PendingMode mode, ResumeMode reopenMode, LocalDateTime from, LocalDateTime to,
                          java.util.Set<String> held, String triggerBy, String requestedBy) {
        JsonNode d = logCollector.batchDetail(id);
        if (d == null || !d.path("batch").hasNonNull("exec_id")) {
            return id + " 건너뜀(상태 확인 실패)";
        }
        JsonNode b = d.path("batch");
        String t1 = b.path("exec_sts_cd").asText("");
        String send = sendStepStatus(d);
        if ("RUNNING".equals(t1) || "WAIT".equals(t1) || "RUNNING".equals(send)) {
            return id + " 건너뜀(실행 · 전송 중)";
        }
        boolean ledgerKnown = held != null || !holds.isEnabled();
        boolean inLedger = held != null && held.contains(id);
        List<String> parts = new ArrayList<>();
        if (inLedger) {
            TransmitHoldClient.Release r = holds.release(id, requestedBy);
            parts.add("커넥터 전송 %s(HTTP %d · %s · %s)".formatted(r.sent() ? "성공" : "실패", r.httpStatus(), r.stepStsCd(), r.message()));
            if (!r.sent()) {
                return id + " " + parts.get(0) + " — 다시 돌지 않음";
            }
        } else if ("WAIT".equals(send)) {
            return id + " 건너뜀(전송 대기인데 " + (ledgerKnown ? "커넥터 보류 장부에 없음" : "커넥터 보류 장부 확인 실패") + " — 보내지 않음)";
        }
        boolean reopenable = REOPENABLE_STS.contains(t1);
        LocalDateTime f = from != null ? from : dtm(b, "target_from_dtm");
        LocalDateTime t = to != null ? to : dtm(b, "target_to_dtm");
        boolean testRun = voiceProps.batch().testJobId().equals(b.path("job_id").asText(""));
        if (mode == PendingMode.REPROCESS) {
            if (reopenable) {
                parts.add(runReopened(id, f, t, triggerBy, testRun, reopenMode, null));
            }
        } else if (!inLedger && send != null && RESEND_STS.contains(send)) {
            if (!ledgerKnown) {
                parts.add("커넥터 보류 장부 확인 실패 — 다시 보내지 않음");   // 커넥터가 든 건을 한 번 더 보낼 수 있다
            } else if (reopenable) {
                parts.add(runReopened(id, f, t, triggerBy, testRun, ResumeMode.FROM_SEND, null));
            } else {
                parts.add("다시 보낼 경로 없음(배치 " + t1 + " · 전송 " + send + ")");
            }
        }
        if (parts.isEmpty()) {
            return id + " 건너뜀(처리할 것 없음 · 배치 " + t1 + " · 전송 " + send + ")";
        }
        return id + " " + String.join(" → ", parts);
    }

    /** {@code <관리자>/reprocess:<배치>} 같은 TRIGGER_BY 에서 관리자만. */
    static String requesterOf(String triggerBy) {
        if (triggerBy == null || triggerBy.isBlank()) {
            return "admin";
        }
        int i = triggerBy.indexOf('/');
        return i > 0 ? triggerBy.substring(0, i) : triggerBy.trim();
    }

    /** 운영에서는 시험 배치(TEST_BATCH · 음성 · 이미지)를 다시 처리 · 전송하지 않는다 — 긴급 재처리 · 클라우드 전송 계획이 부른다. */
    void requireNotTestBatch(JsonNode b, String what) {
        if (testRunGuard.blocked() && voiceProps.batch().testJobId().equals(b.path("job_id").asText(""))) {
            String id = b.path("exec_id").asText("");
            log.warn("[운영 보호] 시험 배치 {} 거절 — execId={}", what, id);
            throw new UserFacingRejection(MSG_TEST_BATCH, what + " 거절 — 시험 배치(TEST_BATCH)는 운영에서 다시 돌지 않는다: execId=" + id);
        }
    }

    /** 원배치가 수용자 이미지 배치인가 — 작업명('수용자 이미지 수집…') 또는 작업 ID({@code IMAGE_COLLECT}). */
    static boolean isImageBatch(JsonNode b) {
        return b.path("job_nm").asText("").startsWith(ImageCollectService.JOB_NM)
                || "IMAGE_COLLECT".equalsIgnoreCase(b.path("job_id").asText(""));
    }

    /** 이미지 원배치가 훑은 창 — T1 구간이 없으면(창을 남기기 전 배치) null = 창 없이 전원. */
    static BatchWindow imageWindowOf(LogCollectorClient.ChainBatch b) {
        return b.targetFrom() != null && b.targetTo() != null && b.targetFrom().isBefore(b.targetTo())
                ? BatchWindow.manual(b.targetFrom(), b.targetTo()) : null;
    }

    /** 재처리 단계(C05) → 이어서 할 단계. */
    public static ResumeMode resumeOf(String stepTypeCd) {
        if (stepTypeCd == null || stepTypeCd.isBlank()) {
            return ResumeMode.FULL;
        }
        StepType step = StepType.parse(stepTypeCd).orElseThrow(() -> new UserFacingRejection(MSG_BAD_STEP,
                "재처리 거절 — 비정형에 없는 단계(C05): " + stepTypeCd + " — COLLECT · ANALYZE · DEIDENT · SEND · STORE 만 재처리할 수 있다"));
        return switch (step) {
            case COLLECT -> ResumeMode.FULL;
            case ANALYZE -> ResumeMode.FROM_ANALYZE;
            // STORE 는 이미지의 마지막 단계(저장 · 매핑) — 이미지 재처리는 단계와 상관없이 실패 · 미처리 건만 다시 돈다
            case DEIDENT, SEND, STORE -> ResumeMode.FROM_SEND;
        };
    }

    /** 데이터 구분 확인. 비정형이 아니면 400 — admin 은 유형별 주소로 보내므로 다른 유형이 왔다면 주소(DB) 설정 오류다. */
    public static void requireUnstructured(String dataTypeCd) {
        if (!DATA_TYPE.equalsIgnoreCase(dataTypeCd == null ? "" : dataTypeCd.trim())) {
            throw new UserFacingRejection(MSG_NOT_UNSTRUCTURED,
                    "요청 거절 — 비정형 수집기는 dataTypeCd=UNSTRUCTURED 만 받는다: " + dataTypeCd + " (admin 주소 설정 확인)");
        }
    }

    // ── 실행(실행기 스레드) ─────────────────────────────────────────────────

    /** 계획대로 돌린다 — 음성, 그리고 켜져 있으면 이미지. 결과 요약을 돌려준다. */
    public String execute(Plan p, BiConsumer<String, Boolean> onExecId) {
        if (p.originExecId() != null) {
            String chained = executeChain(p, onExecId);
            if (chained != null) {
                return chained;
            }
            // 긴급 재처리는 원배치를 같은 ID 로 다시 여는 것만 한다(2026-10-16).
            log.warn("[Unstructured] 긴급 재처리 안 함 — 원배치 {} 의 재처리 체인을 쓸 수 없다(새 실행 ID 로 돌지 않는다)", p.originExecId());
            return "재처리 안 함 — 원배치 %s 의 재처리 체인을 쓸 수 없다(이미 처리됐거나 로그 컬렉터 연결 실패) · 새 실행 ID 로 돌지 않는다"
                    .formatted(p.originExecId());
        }
        VoiceBatchResult v = voice.run(p.window(), null, p.triggerBy(), p.testRun(), p.resume(), p.originExecId(),
                voice.defaultWorkers(), onExecId);
        String sum = "음성 " + v.summary();
        if (p.includeImage()) {
            try {
                // 음성과 같은 창 — 사진도 그 창 안에서 생성·수정된 최신 사진만(1201 수집쿼리) · 주기 창은 기다리지 않고 한 번만 본다(WaitPolicy)
                ImageCollectService.ImageRunResult r = image.runForWindow(new ImageCollectService.ImageRunRequest(
                        null, null, null, null, false, 0L, p.triggerBy(), false, false, null), p.window());
                sum += " · 이미지 execId=%s 대상%d 성공%d 실패%d 건너뜀%d".formatted(
                        r.execId(), r.total(), r.success(), r.fail(), r.skipped());
            } catch (RuntimeException e) {
                // 음성 결과는 이미 남았다 — 이미지 실패가 음성 성공을 덮지 않게 요약에만 적는다
                log.warn("[Unstructured] 이미지 수집 실패(음성은 끝남) — {}", e.getMessage(), e);
                sum += " · 이미지 실패: " + e.getMessage();
            }
        }
        return sum;
    }

    /** 긴급 재처리 체인(2026-10-06 결정) — 실패 배치마다 버튼이 있고(페이지 · 필터로 버튼이 가려지지 않게), 누르면 같은 EXEC_ID 로 다시 열어 돈다. */
    private String executeChain(Plan p, BiConsumer<String, Boolean> onExecId) {
        if (!logCollector.isEnabled()) {
            return null;
        }
        List<LogCollectorClient.ChainBatch> chain = chainOf(p.originExecId(), p.imageOnly());
        if (chain == null || chain.isEmpty()) {
            log.info("[Unstructured] 재처리 체인 없음(원배치 {} 가 실패가 아니거나 로그 컬렉터 호출 실패) — 재처리하지 않는다",
                    p.originExecId());
            return null;
        }
        log.info("[Unstructured] 긴급 재처리 체인 — {} {}건(오래된 순): {}", p.imageOnly() ? "이미지" : "음성", chain.size(),
                chain.stream().map(LogCollectorClient.ChainBatch::execId).toList());
        if (onExecId != null) {
            try {
                onExecId.accept(p.originExecId(), true);   // 접수 응답 — 누른 배치(같은 ID 로 다시 돈다)
            } catch (RuntimeException e) {
                log.warn("[Unstructured] execId 알림 실패(체인은 계속) — {}", e.getMessage());
            }
        }
        List<String> lines = new ArrayList<>();
        java.util.Set<String> held = p.imageOnly() ? null : holds.holds();
        for (LogCollectorClient.ChainBatch b : chain) {
            String id = b.execId();
            if (!p.imageOnly()) {
                // 음성 — 미완료 배치(대기 WAIT 포함)를 오래된 순으로: 보류분 전송 → 실패 건 다시 돌기(processPending)
                ResumeMode mode = id.equals(p.originExecId()) ? p.resume() : ResumeMode.FROM_SEND;
                String line = processPending(id, PendingMode.REPROCESS, mode, b.targetFrom(), b.targetTo(), held, p.triggerBy(),
                        requesterOf(p.triggerBy()));
                lines.add(line);
                log.info("[Unstructured] 체인 — {}", line);
                continue;
            }
            List<JsonNode> failedRows = failedRows(id);
            if (!logCollector.reopenBatch(id, p.triggerBy(), b.targetFrom(), b.targetTo())) {
                lines.add(id + " 다시 열기 실패");
                log.warn("[Unstructured] 체인 — {} 를 다시 열지 못했다(이미 처리됐거나 로그 컬렉터 오류) · 다음 배치로", id);
                continue;
            }
            try {
                ImageCollectService.ImageRunResult r = image.runReopened(new ImageCollectService.ImageRunRequest(
                        null, p.testRun() ? egovframework.unstructured.collector.image.sim.ImageSimulationService.PREFIX : null,
                        null, null, false, 0L, p.triggerBy(), p.testRun(), p.testRun(), null), id, failedRows, imageWindowOf(b));
                lines.add("%s 이미지 대상%d 성공%d 실패%d 건너뜀%d · 원래 실패 %d".formatted(
                        id, r.total(), r.success(), r.fail(), r.skipped(), failedRows.size()));
            } catch (RuntimeException e) {
                // 이 배치만 실패로 닫고 다음 배치로 — 비정형은 건마다 독립이라 앞 배치 실패가 뒤를 막을 이유가 없다
                log.error("[Unstructured] 체인 — {} 재처리 실패(다음 배치로 계속) · {}", id, e.getMessage(), e);
                logCollector.finishBatch(id, "FAIL", 0, null, null, null,
                        LogCollectorClient.FileProcReq.errStackOf("재처리 실패 — " + e.getClass().getSimpleName()));
                lines.add(id + " 실패: " + e.getClass().getSimpleName());
            }
        }
        return "긴급 재처리 체인(%s) %d건 — %s".formatted(p.imageOnly() ? "이미지" : "음성", chain.size(), String.join(" / ", lines));
    }

    /** 음성 배치 한 건을 같은 EXEC_ID 로 다시 열어 그 구간을 {@code mode} 부터 다시 돈다 — 긴급 재처리 체인 · 클라우드 전송(재전송)이 같이 쓴다. */
    String reopenAndRunVoice(String id, LocalDateTime from, LocalDateTime to, String triggerBy, boolean testRun, ResumeMode mode,
                             List<JsonNode> failedRows) {
        return id + " " + runReopened(id, from, to, triggerBy, testRun, mode, failedRows);
    }

    /** {@link #reopenAndRunVoice} 의 본체 — 요약에 배치 ID 를 붙이지 않는다. */
    private String runReopened(String id, LocalDateTime from, LocalDateTime to, String triggerBy, boolean testRun, ResumeMode mode,
                               List<JsonNode> failedRows) {
        if (from == null || to == null || !from.isBefore(to)) {
            log.warn("[Unstructured] {} 는 수집 구간이 없어 건너뛴다", id);
            return "건너뜀(수집 구간 없음)";
        }
        JsonNode t4 = logCollector.fileProcs(id, T4_LIMIT);
        if (t4 == null || !t4.path("rows").isArray()) {
            // 자기 건을 모르면 구간 전체를 훑게 된다 — 다른 배치 건을 가져갈 수 있어 다시 돌지 않는다(Fail-Safe)
            log.warn("[Unstructured] {} 의 T4 를 읽지 못해 다시 돌지 않는다", id);
            return "T4 확인 실패 — 다시 돌지 않음";
        }
        List<JsonNode> rows = failedRows != null ? failedRows : failedOf(t4);
        java.util.Set<String> own = new java.util.HashSet<>();
        t4.path("rows").forEach(n -> own.add(n.path("rec_file_id").asText("")));
        own.remove("");
        if (t4.path("rows").size() >= T4_LIMIT) {
            log.warn("[Unstructured] {} 의 T4 가 {}건 이상 — 자기 건으로 좁히지 않고 구간 전체를 돈다", id, T4_LIMIT);
            own.clear();
        }
        // 다시 열기 전에 — 할 수 있는 일이 있는지 먼저 본다.
        if (voice.noReopenTargets(BatchWindow.manual(from, to), own, testRun)) {
            log.warn("[Unstructured] {} 는 자기 건의 원본이 남아 있지 않다 — 다시 열지 않는다(실패 {}건은 재처리로 해소 불가)",
                    id, rows.size());
            return "건너뜀(원본 없음 — 재처리로 해소 불가 · 실패 %d건)".formatted(rows.size());
        }
        // 다시 도는 단계부터만 지운다 — 앞 단계(예: 분석)를 남겨야 타임라인이 비지 않고 수집 건수도 줄지 않는다(D17).
        if (!logCollector.reopenBatch(id, triggerBy, from, to, mode.reopenFromStep())) {
            log.warn("[Unstructured] {} 를 다시 열지 못했다(이미 처리됐거나 로그 컬렉터 오류)", id);
            return "다시 열기 실패";
        }
        try {
            java.util.Set<String> keys = new java.util.HashSet<>();
            rows.forEach(f -> keys.add(f.path("rec_file_id").asText("")));
            VoiceBatchResult v = voice.run(BatchWindow.manual(from, to), null, triggerBy, testRun, mode, id,
                    voice.defaultWorkers(), null, new VoiceCollectService.Reopened(id, keys, own));
            return "음성 %s 대상%d 성공%d 실패%d 건너뜀%d · 원래 실패 %d".formatted(
                    mode, v.targetCnt(), v.successCnt(), v.failCnt(), v.skippedCnt(), rows.size());
        } catch (RuntimeException e) {
            // 이 배치만 실패로 닫고 다음 배치로 — 비정형은 건마다 독립이라 앞 배치 실패가 뒤를 막을 이유가 없다
            log.error("[Unstructured] {} 다시 돌기 실패(다음 배치로 계속) · {}", id, e.getMessage(), e);
            logCollector.finishBatch(id, "FAIL", 0, null, null, null,
                    LogCollectorClient.FileProcReq.errStackOf("재처리 실패 — " + e.getClass().getSimpleName()));
            return "실패: " + e.getClass().getSimpleName();
        }
    }

    /** 다시 연 배치의 T4 를 읽는 상한 — 이 이상이면 자기 건으로 좁히지 않는다(다 못 읽었을 수 있다). */
    static final int T4_LIMIT = 5000;

    /** 원배치 T4 의 실패 행 — 다시 돈 뒤 '해결됨' 을 가리는 근거. 못 읽으면 빈 목록(이번에 처리한 건만 덮어쓴다). */
    private List<JsonNode> failedRows(String execId) {
        return failedOf(logCollector.fileProcs(execId, T4_LIMIT));
    }

    private static List<JsonNode> failedOf(JsonNode r) {
        List<JsonNode> out = new ArrayList<>();
        if (r != null && r.path("rows").isArray()) {
            r.path("rows").forEach(n -> {
                if ("FAIL".equals(n.path("proc_sts_cd").asText(""))) {
                    out.add(n);
                }
            });
        }
        return out;
    }

    /** 로그 컬렉터 시각 — ISO({@code 2026-10-01T00:00:00}). 공백 구분도 받는다. */
    private static LocalDateTime dtm(JsonNode b, String f) {
        JsonNode v = b.path(f);
        if (v.isMissingNode() || v.isNull() || v.asText().isBlank()) {
            return null;
        }
        try {
            return LocalDateTime.parse(v.asText().trim().replace(' ', 'T'));
        } catch (DateTimeParseException e) {
            return null;
        }
    }
}
