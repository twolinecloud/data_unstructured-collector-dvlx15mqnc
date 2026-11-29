package egovframework.unstructured.collector.batch;

/** admin 연동 응답 래퍼. */
public record AdminLinkResponse<T>(boolean success, int code, int http_status_code, T result) {

    public static <T> AdminLinkResponse<T> of(T result) {
        return new AdminLinkResponse<>(true, 0, 200, result);
    }
}
