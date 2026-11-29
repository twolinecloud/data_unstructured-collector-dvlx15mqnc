package egovframework.unstructured.collector.voice.stt.genon;

/** 사전 검증에서 막혔다 — 제논으로 보내지 않았다. */
public class AudioValidationException extends RuntimeException {

    private final transient AudioInspector.Check check;

    public AudioValidationException(AudioInspector.Check check) {
        super("제논 STT 사전 검증 실패 — " + check.violationText() + " [" + check.summary() + "]");
        this.check = check;
    }

    public AudioInspector.Check check() {
        return check;
    }
}
