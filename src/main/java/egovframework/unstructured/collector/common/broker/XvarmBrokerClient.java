package egovframework.unstructured.collector.common.broker;

import egovframework.unstructured.collector.common.model.VoiceTarget;

/** 보라미 WAS 안에 배포될 XVARM 브로커를 호출한다. */
public interface XvarmBrokerClient {

    /** 파일 추출을 요청하고 완료될 때까지 기다린다. */
    ExtractResult extract(VoiceTarget target);

    /** 배치(EXEC_ID) 단위로 추출을 요청한다 — 재처리 배치가 새로 추출받게 하기 위해서다. */
    default ExtractResult extract(VoiceTarget target, String execId) {
        return extract(target);
    }

    String mode();

    /** 파일 하나를 추출한다 — 대상 모델({@link VoiceTarget}) 없이 문서ID · 파일키로. */
    default ExtractResult extractFile(FileRequest req) {
        throw new UnsupportedOperationException(mode() + " 브로커는 파일 단건 추출을 지원하지 않는다");
    }

    /**
     * @param docId     문서ID — {@code TB_SMSM_CMFI_BS.DOC_ID}
     * @param fileKey   XVARM 파일 키 — {@code ASYSCONTENTELEMENT.FILEKEY}
     * @param requestId 멱등 키 — 같은 값이면 브로커가 다시 추출하지 않는다
     * @param fileName  산출 파일명
     */
    record FileRequest(
            String docId,      // 문서ID — {@code TB_SMSM_CMFI_BS.DOC_ID}
            String fileKey,    // XVARM 파일 키 — {@code ASYSCONTENTELEMENT.FILEKEY}
            String requestId,  // 멱등 키 — 같은 값이면 브로커가 다시 추출하지 않는다
            String fileName    // 산출 파일명
    ) {}

    /** 브로커 요청 키 — {@code VOC-{execId}-{대상키}}. execId 가 없으면 {@code VOC-{대상키}}. */
    static String requestIdOf(VoiceTarget target, String execId) {
        return (execId == null || execId.isBlank())
                ? "VOC-" + target.idempotencyKey()
                : "VOC-" + execId + "-" + target.idempotencyKey();
    }

    /**
     * @param requestId 멱등 키 — 같은 값으로 재요청하면 중복 추출하지 않는다
     * @param filePath  보라미 임시 폴더 내 생성 경로
     * @param fileSize  크기(byte). 모르면 0
     */
    record ExtractResult(
            String requestId,  // 멱등 키 — 같은 값으로 재요청하면 중복 추출하지 않는다
            String filePath,   // 보라미 임시 폴더 내 생성 경로
            long fileSize      // 크기(byte)
    ) {}
}
