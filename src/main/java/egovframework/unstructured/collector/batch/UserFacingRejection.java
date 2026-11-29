package egovframework.unstructured.collector.batch;

/** 관리 화면에 그대로 뜨는 400 거절 — 화면에는 짧은 안내만, 내부 값은 서버 로그에만. */
public class UserFacingRejection extends IllegalArgumentException {

    /** 화면 문구 상한(공백 포함) — 토스트 두 줄. */
    public static final int MAX_MESSAGE_LEN = 60;

    /** 미리 정하지 않은 거절을 화면에 낼 때의 일반 안내(원문은 로그에만). */
    public static final String GENERIC = "요청 값을 확인한 뒤 다시 시도해 주세요.";

    private final String detail;

    /**
     * @param message 화면 안내 — 공백 포함 {@value #MAX_MESSAGE_LEN}자 이내, 내부 변수 · 실행 ID 없이
     * @param detail  서버 로그용 — 내부 값 · 구체적인 거절 사유
     */
    public UserFacingRejection(String message, String detail) {
        super(message);
        this.detail = detail;
    }

    /** 서버 로그용 자세한 사유. */
    public String detail() {
        return detail;
    }

    /** 화면(400 본문 {@code message})에 낼 문구 — 이 예외면 그 안내, 아니면 일반 안내. */
    public static String messageOf(IllegalArgumentException e) {
        return e instanceof UserFacingRejection ? e.getMessage() : GENERIC;
    }

    /** 로그에 남길 사유 — 이 예외면 자세한 사유, 아니면 원문. */
    public static String detailOf(IllegalArgumentException e) {
        return e instanceof UserFacingRejection r ? r.detail() : e.getMessage();
    }
}
