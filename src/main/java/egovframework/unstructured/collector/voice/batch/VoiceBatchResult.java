package egovframework.unstructured.collector.voice.batch;

import com.fasterxml.jackson.annotation.JsonProperty;
import egovframework.unstructured.collector.common.model.FileProcOutcome;

import java.util.List;
import java.util.Map;

/** 배치 1회 실행 결과. */
public record VoiceBatchResult(
        String execId,                   // 로그 컬렉터가 채번한 EXEC_ID
        boolean execIdFromCollector,     // EXEC_ID 를 컬렉터가 채번했는가(T1 이 실제로 열렸는가)
        String window,                   // 처리한 시간창
        int targetCnt,                   // 조회된 대상 수
        int successCnt,                  // STT·에이전트 커넥터 전송까지 성공한 수
        int failCnt,                     // 실패 수
        int skippedCnt,                  // 이미 처리되어 건너뛴 수(멱등)
        long elapsedMs,                  // 소요 시간
        Map<String, String> transfer,    // STT 결과를 보낸 곳
        List<StepLog> steps,             // 로그 컬렉터에 남긴 T2 단계 기록(COLLECT · ANALYZE · SEND)
        List<FileProcOutcome> outcomes,  // 파일별 결과(= T4 행)
        boolean canceled                 // 사용자가 도중에 멈췄는가 — 남은 건은 {@code 건너뜀(중단됨)} 으로 들어 있다
) {

    /** 중단이 아닌 보통의 배치 — 기존 호출부를 그대로 둔다. */
    public VoiceBatchResult(String execId, boolean execIdFromCollector, String window,
                            int targetCnt, int successCnt, int failCnt, int skippedCnt,
                            long elapsedMs, Map<String, String> transfer,
                            List<StepLog> steps, List<FileProcOutcome> outcomes) {
        this(execId, execIdFromCollector, window, targetCnt, successCnt, failCnt, skippedCnt,
                elapsedMs, transfer, steps, outcomes, false);
    }

    /** T2 단계 1행의 요약 — 컬렉터에 보낸 값 그대로다. */
    public record StepLog(
            String stepTypeCd,  // C05 — COLLECT / ANALYZE / SEND
            String stepLogId,   // 컬렉터가 채번한 STEP_LOG_ID
            String stepStsCd,   // C04 — SUCCESS / PARTIAL / FAIL
            long inCnt,         // 들어온 건수
            long outCnt,        // 다음 단계로 넘긴 건수
            long errCnt,        // 이 단계에서 실패한 건수
            int elapsedSec,     // 소요(초)
            boolean logged,     // 컬렉터에 실제로 적재됐는가
            String errStack     // 이 단계의 대표 실패 사유 {@code [코드] [단계] 상세}
    ) {

        /** 사유 없이 — 기존 호출부를 그대로 둔다. */
        public StepLog(String stepTypeCd, String stepLogId, String stepStsCd,
                       long inCnt, long outCnt, long errCnt, int elapsedSec, boolean logged) {
            this(stepTypeCd, stepLogId, stepStsCd, inCnt, outCnt, errCnt, elapsedSec, logged, null);
        }
    }

    /** 배치 상태 코드(C04) — 하나도 실패하지 않았으면 SUCCESS, 일부만 성공이면 PARTIAL. */
    @JsonProperty("execStsCd")
    public String execStsCd() {
        if (canceled) {
            return "CANCELED";
        }
        if (failCnt == 0) {
            return "SUCCESS";
        }
        return successCnt > 0 ? "PARTIAL" : "FAIL";
    }

    /** 배치 대표 오류 한 줄(T1.ERR_MSG 후보) — 실패 건의 사유 중 가장 많은 것. 실패가 없으면 null. */
    @JsonProperty("errMsg")
    public String errMsg() {
        if (failCnt == 0 || outcomes == null) {
            return null;
        }
        java.util.Map<String, Integer> freq = new java.util.LinkedHashMap<>();
        for (FileProcOutcome o : outcomes) {
            if (o.isFail() && o.errMsg() != null) {
                freq.merge(o.errMsg(), 1, Integer::sum);
            }
        }
        String top = null;
        int max = 0;
        for (var e : freq.entrySet()) {
            if (e.getValue() > max) {
                max = e.getValue();
                top = e.getKey();
            }
        }
        if (top == null) {
            return null;
        }
        return freq.size() > 1 ? top + " (외 " + (failCnt - max) + "건 다른 사유)" : top;
    }

    public String summary() {
        return "execId=%s %s 대상%d 성공%d 실패%d 건너뜀%d (%.1f초) · 전송 %s"
                .formatted(execId, window, targetCnt, successCnt, failCnt, skippedCnt,
                        elapsedMs / 1000.0, transfer == null ? "-" : transfer);
    }
}
