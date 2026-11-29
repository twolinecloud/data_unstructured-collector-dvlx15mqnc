package egovframework.unstructured.collector.common.sync;

import egovframework.unstructured.collector.common.model.VoiceTarget;
import lombok.extern.log4j.Log4j2;
import org.springframework.stereotype.Component;

/** 전화 파일 — 운영 경로. */
@Log4j2
@Component
public class EsbPhoneFileProvider implements PhoneFileProvider {

    @Override
    public void request(VoiceTarget target) {
        // INFO 로 남긴다.
        log.info("[PhoneFile:ESB] 파일 요청 — ESB 전화 연계 프로바이더가 수신 디렉터리에 떨궈 주기를 기다린다 ({})",
                target.shortId());
    }

    @Override
    public String mode() {
        return "ESB";
    }
}
