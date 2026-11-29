package egovframework.unstructured.collector.image.model;

/** 이미지 형식 — 매직 넘버로 판별한다. */
public enum ImageFormat {
    JPG("jpg", "image/jpeg"),  // JPEG
    PNG("png", "image/png"),   // PNG
    GIF("gif", "image/gif"),   // GIF
    BMP("bmp", "image/bmp"),   // BMP
    TIF("tif", "image/tiff");  // TIFF

    private final String ext;
    private final String mediaType;

    ImageFormat(String ext, String mediaType) {
        this.ext = ext;
        this.mediaType = mediaType;
    }

    public String ext() {
        return ext;
    }

    /** 응답 {@code Content-Type} — 사진 파일 제공 API 가 쓴다. */
    public String mediaType() {
        return mediaType;
    }

    /** 저장 파일 확장자로 형식을 찾는다 — 저장소는 매직 넘버로 판별한 {@link #ext()} 를 확장자로 쓴다({@code ImageFileStore.save}). */
    public static ImageFormat fromExt(String ext) {
        if (ext == null) {
            return null;
        }
        String e = ext.trim().toLowerCase(java.util.Locale.ROOT);
        for (ImageFormat f : values()) {
            if (f.ext.equals(e)) {
                return f;
            }
        }
        return switch (e) {
            case "jpeg" -> JPG;
            case "tiff" -> TIF;
            default -> null;
        };
    }

    /** 이 형식들의 {@code Content-Type} 중 하나인가 — {@code Files.probeContentType} 결과를 거를 때. */
    public static ImageFormat fromMediaType(String mediaType) {
        if (mediaType == null) {
            return null;
        }
        String m = mediaType.trim().toLowerCase(java.util.Locale.ROOT);
        for (ImageFormat f : values()) {
            if (f.mediaType.equals(m)) {
                return f;
            }
        }
        return null;
    }

    /** @return 판별된 형식. 이미지가 아니면 null */
    public static ImageFormat detect(byte[] b) {
        if (b == null || b.length < 4) {
            return null;
        }
        if (u(b[0]) == 0xFF && u(b[1]) == 0xD8 && u(b[2]) == 0xFF) {
            return JPG;
        }
        if (u(b[0]) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') {
            return PNG;
        }
        if (b[0] == 'G' && b[1] == 'I' && b[2] == 'F' && b[3] == '8') {
            return GIF;
        }
        if (b[0] == 'B' && b[1] == 'M') {
            return BMP;
        }
        if ((b[0] == 'I' && b[1] == 'I' && b[2] == 42 && b[3] == 0) || (b[0] == 'M' && b[1] == 'M' && b[2] == 0 && b[3] == 42)) {
            return TIF;
        }
        return null;
    }

    private static int u(byte x) {
        return x & 0xFF;
    }
}
