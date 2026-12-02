package egovframework.unstructured.collector.image.model;

/** 수집할 수용자 사진 한 건 — 보라미 조회 3단계의 결과. */
public record ImageTarget(
        String corrNo,
        int imageSn,
        String imageCmmnFileId,
        String docId,            // 2단계 결과
        String fileKey,          // 3단계 결과
        String fileName,
        boolean encrypted,       // 공통파일기본의 암호화 여부 — {@code 'N'} 인 파일을 복호화하면 원본이 깨진다
        String regYmd            // 사진 행 생성일 YYYYMMDD(CRT_DT · 없으면 00000000) · SAVE_NAME 이름에 쓴다(1203)
) {

    /** 1단계만 채운 건 — 2·3단계가 채운다. */
    public static ImageTarget latest(String corrNo, int imageSn, String imageCmmnFileId, String regYmd) {
        return new ImageTarget(corrNo, imageSn, imageCmmnFileId, null, null, null, true, regYmd);
    }

    /** 생성일 없이 — 시험이 만든다({@code regYmd = null}). */
    public ImageTarget(String corrNo, int imageSn, String imageCmmnFileId, String docId, String fileKey,
                       String fileName, boolean encrypted) {
        this(corrNo, imageSn, imageCmmnFileId, docId, fileKey, fileName, encrypted, null);
    }

    public ImageTarget withFile(String docId, String fileKey, String fileName, boolean encrypted) {
        return new ImageTarget(corrNo, imageSn, imageCmmnFileId, docId, fileKey, fileName, encrypted, regYmd);
    }

    /** 브로커 요청 키 — {@code IMG-{execId}-{교정번호}-{순번}}. 배치마다 달라 브로커 멱등 캐시에 걸리지 않는다. */
    public String requestId(String execId) {
        return "IMG-" + execId + "-" + corrNo + "-" + imageSn;
    }

    /** 수신 폴더에 떨어질 이름 — 접견 음성 파일과 섞이지 않게 접두를 둔다. */
    public String receiveName() {
        return "img_" + corrNo + "_" + imageSn + ".bin";
    }

    public String shortId() {
        return corrNo + "#" + imageSn;
    }
}
