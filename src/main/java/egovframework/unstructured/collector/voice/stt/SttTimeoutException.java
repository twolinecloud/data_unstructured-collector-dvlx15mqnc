package egovframework.unstructured.collector.voice.stt;

/** STT 가 정해진 시간 안에 답하지 않았다. */
public class SttTimeoutException extends RuntimeException {

    public SttTimeoutException(String message) {
        super(message);
    }
}
