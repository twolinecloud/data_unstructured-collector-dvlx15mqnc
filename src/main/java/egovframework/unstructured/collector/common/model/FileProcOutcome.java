package egovframework.unstructured.collector.common.model;

/** 파일 1건의 처리 결과 — T4({@code TB_FILE_PROC_LOG}) 1행에 대응한다. */
public record FileProcOutcome(
        VoiceTarget target,  // 대상
        ProcStatus status,   // 결과
        String errMsg,       // 실패 사유(성공 시 null)
        String failedStep,   // 실패한 단계(C05)
        long fileSize,       // 처리한 파일 크기(byte)
        int sttChars,        // STT 결과 글자 수
        String sttPath,      // STT 결과를 보낸 곳({@code agent-connector:…/{건ID}.json})
        long elapsedMs       // 소요 시간
) {

    /** 수집 — {@link StepType#COLLECT} 의 코드. 문자열 상수로 두는 것은 단계 비교가 문자열(T2 · 화면 · 응답)이라서다. */
    public static final String STEP_COLLECT = "COLLECT";
    /** 정제/분석(STT) — {@link StepType#ANALYZE}. */
    public static final String STEP_ANALYZE = "ANALYZE";
    /**
     * 비식별 — STT 전사를 에이전트 커넥터에서 가린다. {@link StepType#DEIDENT}. 실패한 건은 <b>원문을 보내지 않고</b> 이 단계 실패로 남는다.
     */
    public static final String STEP_DEIDENT = "DEIDENT";
    /** 적재/전송 — STT 결과를 에이전트 커넥터 bypass API 로 보내고 그 건의 임시 파일을 지운다. */
    public static final String STEP_SEND = "SEND";

    public static FileProcOutcome success(VoiceTarget t, long size, int chars, String sttPath, long ms) {
        return new FileProcOutcome(t, ProcStatus.SUCCESS, null, null, size, chars, sttPath, ms);
    }

    /** 실패 — 어느 단계에서 났는지 함께 남긴다. */
    public static FileProcOutcome fail(VoiceTarget t, String step, String msg, long ms) {
        return new FileProcOutcome(t, ProcStatus.FAIL, msg, step, 0L, 0, null, ms);
    }

    public static FileProcOutcome skipped(VoiceTarget t, String reason) {
        return new FileProcOutcome(t, ProcStatus.SKIPPED, reason, null, 0L, 0, null, 0L);
    }

    public boolean isSuccess() {
        return status == ProcStatus.SUCCESS;
    }

    public boolean isFail() {
        return status == ProcStatus.FAIL;
    }

    public boolean failedAt(String step) {
        return isFail() && step.equals(failedStep);
    }

    /**
     * T4 에 남길 단계 — 실패면 실패한 단계, 성공이면 마지막까지 간 단계(SEND), 건너뜀이면 null(T4 에 남기지 않는다).
     */
    public StepType stepTypeForLog() {
        if (isFail()) {
            return StepType.parse(failedStep).orElse(StepType.COLLECT);
        }
        return isSuccess() ? StepType.SEND : null;
    }
}
