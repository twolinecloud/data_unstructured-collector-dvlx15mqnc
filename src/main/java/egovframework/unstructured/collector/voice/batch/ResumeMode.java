package egovframework.unstructured.collector.voice.batch;

/** 재처리(Resume) 시작점 — 보존물이 없으면 앞 단계로 내려간다. */
public enum ResumeMode {
    FULL,          // 수집부터 전부
    FROM_ANALYZE,  // STT 부터(보존된 복호화 오디오 {@code decrypted_*})
    FROM_SEND;     // 에이전트 커넥터 전송부터(보존된 전사 {@code stt_temp}). 전송에서 깨진 건을 STT 없이 다시 보낸다

    /** 보존된 전사(stt_temp)에서 시작하는가. */
    public boolean fromTranscript() {
        return this == FROM_SEND;
    }

    /** 로그 컬렉터 reopen 에 넘길 시작 단계(T2 {@code STEP_TYPE_CD}) — 이 단계와 그 뒤만 지워진다. */
    public String reopenFromStep() {
        return switch (this) {
            case FULL -> null;
            case FROM_ANALYZE -> "ANALYZE";
            case FROM_SEND -> "DEIDENT";
        };
    }
}
