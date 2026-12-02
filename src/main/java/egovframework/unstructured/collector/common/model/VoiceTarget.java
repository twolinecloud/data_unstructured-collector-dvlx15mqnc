package egovframework.unstructured.collector.common.model;

import java.time.LocalDateTime;

/** 수집 대상 1건 — 보라미 조회 결과를 담는다. */
public record VoiceTarget(
        VoiceKind kind,            // 접견 / 전화
        String corrNo,             // 교정번호 {@code CORR_NO}
        String idempotencyKey,     // 중복 처리 방지 키 — 접견 {@code TARE_FILE_NO}, 전화 {@code VRFC_ESTL_ID}
        String docId,              // 접견 전용 — {@code TB_SMSM_CMFI_BS.DOC_ID}
        String fileKey,            // 접견 전용 — {@code XVARM.ASYSCONTENTELEMENT.FILEKEY}
        boolean encrypted,         // 암호화 여부 — 접견은 {@code CMMN_FILE_ENC_YN}
        String decryptKey,         // 전화 전용 — {@code TELP_RECRD_FILE_ID} 가 복호화 KEY 를 겸한다
        String srcFilePath,        // 원본 경로명 ({@code TARE_FLPTH_NM} / {@code TELP_RECRD_FLPTH_NM})
        String srcFileName,        // 원본 파일명 — ESB 수신 파일이 {@code .DAT} 로 바뀌므로 포맷 판별에 쓴다
        String sourceSttPath,      // 전화 전용 — {@code TELP_STT_FLPTH_NM}
        LocalDateTime occurredAt,  // 접견일자 / 통화시작일시
        String docFileName,        // 접견 전용 — 공통파일기본 {@code TB_SMSM_CMFI_BS.FILE_NM}(원본 파일명)
        String cmmnFileId          // 접견 전용 — 공통파일 ID({@code TBLT_RECRD_FILE_ID} = {@code CMMN_FILE_ID}) · SAVE_NAME 규칙의 이름에 쓴다
) {

    /** 공통파일 ID 없이 — 옛 호출 · 시험이 만든다({@code cmmnFileId = null}). */
    public VoiceTarget(VoiceKind kind, String corrNo, String idempotencyKey, String docId, String fileKey,
                       boolean encrypted, String decryptKey, String srcFilePath, String srcFileName,
                       String sourceSttPath, LocalDateTime occurredAt, String docFileName) {
        this(kind, corrNo, idempotencyKey, docId, fileKey, encrypted, decryptKey, srcFilePath, srcFileName,
                sourceSttPath, occurredAt, docFileName, null);
    }

    /** 공통파일 원본 파일명 없이 — 전화 · Mock · 시험이 만든다({@code docFileName = null}). */
    public VoiceTarget(VoiceKind kind, String corrNo, String idempotencyKey, String docId, String fileKey,
                       boolean encrypted, String decryptKey, String srcFilePath, String srcFileName,
                       String sourceSttPath, LocalDateTime occurredAt) {
        this(kind, corrNo, idempotencyKey, docId, fileKey, encrypted, decryptKey, srcFilePath, srcFileName,
                sourceSttPath, occurredAt, null);
    }

    /** 로그·파일명에 쓸 짧은 식별자. 교정번호는 그 자체로 민감하므로 노출하지 않는다. */
    public String shortId() {
        return kind.name().toLowerCase() + "-" + idempotencyKey;
    }

    /** 보라미가 이미 STT 결과를 가지고 있는가 — 사실이면 우리가 다시 돌릴 필요가 없다. */
    public boolean hasSourceStt() {
        return sourceSttPath != null && !sourceSttPath.isBlank();
    }
}
