package egovframework.unstructured.collector.common.decrypt;

import egovframework.unstructured.collector.common.model.VoiceFile;
import egovframework.unstructured.collector.common.model.VoiceKind;
import lombok.extern.log4j.Log4j2;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/** 전화 녹음 복호화 — {@code JAVA ARIA-128 bit / AES-256}, 키는 {@code TELP_RECRD_FILE_ID}. */
@Log4j2
@Component
@Order(20)          // PhoneSimAesDecryptor(10) 가 Mock 데이터를 먼저 걸러 간다
public class PhoneAriaDecryptor implements AudioDecryptor {

    @Override
    public boolean supports(VoiceFile file) {
        return file.target().kind() == VoiceKind.PHONE
                && file.target().encrypted()
                && file.target().decryptKey() != null;
    }

    @Override
    public VoiceFile decrypt(VoiceFile file) {
        throw new UnsupportedOperationException(
                "전화 복호화 사양 미확정 — 알고리즘(ARIA-128/AES-256)·키 파생·모드/IV 가 정해지지 않았다. "
                        + "계획서 11장 Q13 참조. 확정 전에는 voice.decrypt.mode=SKIP 으로 둔다.");
    }

    @Override
    public String name() {
        return "PHONE_ARIA";
    }
}
