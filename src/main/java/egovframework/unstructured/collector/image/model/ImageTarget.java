package egovframework.unstructured.collector.image.model;

/** 수집할 수용자 사진 한 건 — 보라미 조회 2단계(사진 원장 → 공통파일기본)의 결과. */
public record ImageTarget(
        String corrNo,
        int imageSn,
        String imageCmmnFileId,
        String docId,            // 2단계 결과 — 동기화 폴더에서 찾는 키
        String fileName,
        boolean encrypted,       // 공통파일기본의 암호화 여부 — {@code 'N'} 인 파일을 복호화하면 원본이 깨진다
        String regYmd            // 사진 행 생성일 YYYYMMDD(CRT_DT · 없으면 00000000) · SAVE_NAME 이름에 쓴다(1203)
) {

    /** 1단계만 채운 건 — 2단계가 채운다. */
    public static ImageTarget latest(String corrNo, int imageSn, String imageCmmnFileId, String regYmd) {
        return new ImageTarget(corrNo, imageSn, imageCmmnFileId, null, null, true, regYmd);
    }

    /** 생성일 없이 — 시험이 만든다({@code regYmd = null}). */
    public ImageTarget(String corrNo, int imageSn, String imageCmmnFileId, String docId, String fileName, boolean encrypted) {
        this(corrNo, imageSn, imageCmmnFileId, docId, fileName, encrypted, null);
    }

    public ImageTarget withFile(String docId, String fileName, boolean encrypted) {
        return new ImageTarget(corrNo, imageSn, imageCmmnFileId, docId, fileName, encrypted, regYmd);
    }

    public String shortId() {
        return corrNo + "#" + imageSn;
    }
}
