package egovframework.unstructured.collector.common.decrypt;

import egovframework.unstructured.collector.common.model.VoiceFile;

/** 암호화된 음성 파일을 푼다 — ⚠ 전화 복호화의 주체가 확정되지 않았다(계획서 Q13). */
public interface AudioDecryptor {

    /** 이 구현이 해당 파일을 처리할 수 있는가. */
    boolean supports(VoiceFile file);

    /** 복호화한다. */
    VoiceFile decrypt(VoiceFile file);

    String name();
}
