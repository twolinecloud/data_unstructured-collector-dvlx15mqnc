package egovframework.unstructured.collector.common.decrypt;

import egovframework.unstructured.collector.common.model.VoiceFile;
import lombok.extern.log4j.Log4j2;
import org.springframework.stereotype.Component;

/** 아무것도 하지 않는 복호화기 — 파일을 그대로 통과시킨다. */
@Log4j2
@Component
public class NoopDecryptor implements AudioDecryptor {

    @Override
    public boolean supports(VoiceFile file) {
        return true;   // 최후의 기본값 — DecryptService 가 가장 마지막에 고른다
    }

    @Override
    public VoiceFile decrypt(VoiceFile file) {
        log.debug("[Decrypt:NOOP] 통과 — {}", file.path().getFileName());
        return file;
    }

    @Override
    public String name() {
        return "NOOP";
    }
}
