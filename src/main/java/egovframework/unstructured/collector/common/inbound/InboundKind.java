package egovframework.unstructured.collector.common.inbound;

/** 동기화 폴더 종류 — 보라미 배치가 접견 · 사진을 다른 폴더에 넣는다(회의 1126 D5 · 상대가 전송 뒤 지우므로 나눈다). */
public enum InboundKind {
    MEET("접견"),   // {@code voice.dirs.receive-meet}({@code {ROOT}/esb/meet})
    PHOTO("사진");  // {@code voice.dirs.receive-photo}({@code {ROOT}/esb/photo})

    private final String label;

    InboundKind(String label) {
        this.label = label;
    }

    /** 로그 · 사유에 쓰는 이름. */
    public String label() {
        return label;
    }
}
