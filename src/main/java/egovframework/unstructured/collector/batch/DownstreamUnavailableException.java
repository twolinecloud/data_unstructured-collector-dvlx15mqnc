package egovframework.unstructured.collector.batch;

/** 관리 화면 요청을 하위 시스템(로그 컬렉터 · 에이전트 커넥터 보류 장부)을 못 읽어 처리하지 못함 — 503. */
public class DownstreamUnavailableException extends RuntimeException {

    private final String detail;

    public DownstreamUnavailableException(
            String message,  // 화면 안내 — 공백 포함 60자 이내, 내부 값 없이
            String detail    // 서버 로그용 — 하위 주소 · 원인
    ) {
        super(message);
        this.detail = detail;
    }

    /** 서버 로그용 자세한 사유. */
    public String detail() {
        return detail;
    }
}
