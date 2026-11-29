package egovframework.unstructured.collector.common.inbound;

import egovframework.unstructured.collector.common.config.VoiceProperties.InboundNaming;
import egovframework.unstructured.collector.common.model.VoiceTarget;

import java.util.Locale;

/** 동기화 폴더에서 찾을 파일 하나 — DB 조회 결과로 만든다(계획서 2.3.1). */
public record InboundKey(
        InboundKind kind,     // 접견 · 사진 — 어느 폴더에서 찾나
        String docId,         // 공통파일 DOC_ID(= XVARM ELEMENTID)
        String originalName,  // 원본 파일명 — ORIGINAL 규칙에서 찾는 이름
        String ext,           // 기대 확장자(소문자 · 점 없이) — 공통파일 {@code FILE_NM} 에서 얻는다
        String bizKey         // 건을 가리는 키(기록용) — 접견 녹취 키({@code TARE_FILE_NO}) · 사진 {@code 교정번호#순번}
) {

    /** 접견 한 건 — 확장자는 공통파일 원본명(없으면 녹취 파일명)에서. */
    public static InboundKey meet(VoiceTarget t) {
        String extSource = t.docFileName() != null && !t.docFileName().isBlank() ? t.docFileName() : t.srcFileName();
        return new InboundKey(InboundKind.MEET, t.docId(), t.srcFileName(), extOf(extSource), t.idempotencyKey());
    }

    /** 사진 한 건 — 공통파일 {@code FILE_NM} 이 원본명이자 확장자 출처다. */
    public static InboundKey photo(String docId, String fileName, String bizKey) {
        return new InboundKey(InboundKind.PHOTO, docId, fileName, extOf(fileName), bizKey);
    }

    /** 찾을 수 있는 건인가 — 규칙이 쓰는 이름이 비어 있으면 찾을 수 없다. */
    public boolean searchable(InboundNaming naming) {
        String v = naming == InboundNaming.ORIGINAL ? originalName : docId;
        return v != null && !v.isBlank();
    }

    /** 인덱스에서 찾을 이름(소문자) — DOC_ID 규칙이면 stem, ORIGINAL 이면 전체 이름. */
    public String lookupName(InboundNaming naming) {
        String v = naming == InboundNaming.ORIGINAL ? originalName : docId;
        return v == null ? null : v.trim().toLowerCase(Locale.ROOT);
    }

    /** 사유 · 로그에 쓰는 찾는 이름 — DOC_ID 규칙이면 {@code {DOC_ID}.*}. */
    public String expectedLabel(InboundNaming naming) {
        if (naming == InboundNaming.ORIGINAL) {
            return String.valueOf(originalName);
        }
        return docId + ".*";
    }

    /** 보라미가 이 건을 폴더에 넣을 때의 이름 — 동기화 폴더 흉내(시뮬레이터)가 쓴다. */
    public String placedName(InboundNaming naming, String fallbackExt) {
        if (naming == InboundNaming.MANIFEST || !searchable(naming)) {
            return null;
        }
        String name = naming == InboundNaming.ORIGINAL
                ? originalName.trim()
                : docId.trim() + "." + (ext == null || ext.isEmpty() ? fallbackExt : ext);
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
