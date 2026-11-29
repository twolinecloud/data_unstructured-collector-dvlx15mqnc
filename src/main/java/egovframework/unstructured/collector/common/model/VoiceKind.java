package egovframework.unstructured.collector.common.model;

/** 음성 종류 — 수집 경로가 완전히 다르다. */
public enum VoiceKind {

    /** 접견 녹음 — TB_RERD_TFIN_DS → TB_SMSM_CMFI_BS → XVARM.ASYSCONTENTELEMENT */
    MEET("접견"),

    /** 전화 녹음 — TB_IMPH_UCDR_DS 단일 테이블 */
    PHONE("전화");

    private final String label;

    VoiceKind(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
