package egovframework.unstructured.collector.common.inbound;

import egovframework.unstructured.collector.common.config.VoiceProperties.InboundNaming;
import egovframework.unstructured.collector.common.model.VoiceTarget;

import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** 동기화 폴더에서 찾을 파일 하나 — DB 조회 결과로 만든다(계획서 2.3.1). */
public record InboundKey(
        InboundKind kind,     // 접견 · 사진 — 어느 폴더에서 찾나
        String docId,         // 공통파일 DOC_ID(= XVARM ELEMENTID)
        String originalName,  // 원본 파일명 — ORIGINAL 규칙에서 찾는 이름
        String ext,           // 기대 확장자(소문자 · 점 없이) — 공통파일 {@code FILE_NM} 에서 얻는다
        String bizKey,        // 건을 가리는 키(기록용) — 접견 녹취 키({@code TARE_FILE_NO}) · 사진 {@code 교정번호#순번}
        String saveStem       // SAVE_NAME 규칙의 이름(확장자 빼고) — 1203 수집쿼리 SAVE_FILE_NM 과 같은 식 · 못 만들면 null
) {

    /** 저장 이름 앞머리 — 접견 · 사진이 같은 수신 폴더에 떨어져도 갈린다. */
    public static final String MEET_PREFIX = "MEET";
    public static final String PHOTO_PREFIX = "PHOTO";

    /** SAVE_NAME 규칙 없이 — 시험 · 브로커 방식이 만든다({@code saveStem = null}). */
    public InboundKey(InboundKind kind, String docId, String originalName, String ext, String bizKey) {
        this(kind, docId, originalName, ext, bizKey, null);
    }

    /** 접견 한 건 — 확장자는 공통파일 원본명(없으면 녹취 파일명)에서. */
    public static InboundKey meet(VoiceTarget t) {
        String extSource = t.docFileName() != null && !t.docFileName().isBlank() ? t.docFileName() : t.srcFileName();
        return new InboundKey(InboundKind.MEET, t.docId(), t.srcFileName(), extOf(extSource), t.idempotencyKey(),
                saveStem(MEET_PREFIX, t.corrNo(), regYmd(t.occurredAt()), t.idempotencyKey(), t.cmmnFileId()));
    }

    /** 사진 한 건 — 공통파일 {@code FILE_NM} 이 원본명이자 확장자 출처다. SAVE_NAME 규칙의 이름은 만들지 않는다. */
    public static InboundKey photo(String docId, String fileName, String bizKey) {
        return new InboundKey(InboundKind.PHOTO, docId, fileName, extOf(fileName), bizKey);
    }

    /** 사진 한 건 — 교정번호 · 생성일 · 순번 · 공통파일 ID 로 SAVE_NAME 규칙의 이름까지 만든다. */
    public static InboundKey photo(String docId, String fileName, String corrNo, String regYmd, int imageSn, String cmmnFileId) {
        return new InboundKey(InboundKind.PHOTO, docId, fileName, extOf(fileName), corrNo + "#" + imageSn,
                saveStem(PHOTO_PREFIX, corrNo, regYmd, String.valueOf(imageSn), cmmnFileId));
    }

    /** 생성일 표기 — 접견 · 사진 행 {@code CRT_DT} 의 YYYYMMDD · 없으면 {@code 00000000}(1203 수집쿼리 NVL 과 같다). */
    public static String regYmd(java.time.LocalDateTime crtDt) {
        return crtDt == null ? NO_REG_YMD : crtDt.format(YMD);
    }

    /** 생성일 표기 — JDBC 시각 그대로(시각대 변환 없이). */
    public static String regYmd(java.sql.Timestamp crtDt) {
        return regYmd(crtDt == null ? null : crtDt.toLocalDateTime());
    }

    /** 생성일이 없을 때 이름에 넣는 값. */
    public static final String NO_REG_YMD = "00000000";

    private static final DateTimeFormatter YMD = DateTimeFormatter.ofPattern("yyyyMMdd");

    /**
     * SAVE_NAME 규칙의 이름(확장자 빼고) — {@code {앞머리}_{값1}_{값2}…}. 1203 수집쿼리의 SAVE_FILE_NM 과 같은 식이다
     * (접견 = 교정번호 · 생성일 · 녹취키 · 공통파일 ID · 사진 = 교정번호 · 생성일 · 순번 · 공통파일 ID):
     * 각 값에서 영문 · 숫자 · '-' 밖의 문자는 '-' 로 바꾼다. 값이 하나라도 비면 null(찾을 수 없는 건).
     */
    public static String saveStem(String prefix, String... parts) {
        StringBuilder sb = new StringBuilder(prefix);
        for (String p : parts) {
            if (blank(p)) {
                return null;
            }
            sb.append('_').append(safe(p));
        }
        return sb.toString();
    }

    private static String safe(String v) {
        return v.trim().replaceAll("[^0-9A-Za-z-]", "-");
    }

    private static boolean blank(String v) {
        return v == null || v.isBlank();
    }

    /** 규칙이 쓰는 이름 — ORIGINAL 은 원본 파일명 · SAVE_NAME 은 저장 이름 stem · 그 밖은 DOC_ID. */
    private String nameFor(InboundNaming naming) {
        return switch (naming) {
            case ORIGINAL -> originalName;
            case SAVE_NAME -> saveStem;
            default -> docId;
        };
    }

    /** 찾을 수 있는 건인가 — 규칙이 쓰는 이름이 비어 있으면 찾을 수 없다. */
    public boolean searchable(InboundNaming naming) {
        String v = nameFor(naming);
        return v != null && !v.isBlank();
    }

    /** 인덱스에서 찾을 이름(소문자) — ORIGINAL 이면 전체 이름, 그 밖은 stem. */
    public String lookupName(InboundNaming naming) {
        String v = nameFor(naming);
        return v == null ? null : v.trim().toLowerCase(Locale.ROOT);
    }

    /** 사유 · 로그에 쓰는 찾는 이름 — DOC_ID 규칙이면 {@code {DOC_ID}.*} · SAVE_NAME 이면 {@code {저장 이름}.*}. */
    public String expectedLabel(InboundNaming naming) {
        if (naming == InboundNaming.ORIGINAL) {
            return String.valueOf(originalName);
        }
        return nameFor(naming) + ".*";
    }

    /** 보라미가 이 건을 폴더에 넣을 때의 이름 — 동기화 폴더 흉내(시뮬레이터)가 쓴다. */
    public String placedName(InboundNaming naming, String fallbackExt) {
        if (naming == InboundNaming.MANIFEST || !searchable(naming)) {
            return null;
        }
        String name = naming == InboundNaming.ORIGINAL
                ? originalName.trim()
                : nameFor(naming).trim() + "." + (ext == null || ext.isEmpty() ? fallbackExt : ext);
        boolean unsafe = name.contains("/") || name.contains("\\") || name.contains("..") || name.startsWith(".")
                || name.indexOf('\0') >= 0;
        return unsafe ? null : name;
    }

    /** 파일명의 확장자(소문자 · 점 없이). 없으면 빈 문자열. */
    static String extOf(String fileName) {
        if (fileName == null) {
            return "";
        }
        String n = fileName.trim();
        int slash = Math.max(n.lastIndexOf('/'), n.lastIndexOf('\\'));
        if (slash >= 0) {
            n = n.substring(slash + 1);
        }
        int dot = n.lastIndexOf('.');
        return dot > 0 && dot < n.length() - 1 ? n.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
    }
}
