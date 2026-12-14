package egovframework.unstructured.collector.common.sync;

import egovframework.unstructured.collector.common.model.VoiceTarget;
import lombok.extern.log4j.Log4j2;
import org.springframework.stereotype.Component;

/** 전화 파일 — 운영 경로 · 연계 스펙이 확정되면 여기에 실제 요청을 채운다. */
@Log4j2
@Component
public class EsbPhoneFileProvider implements PhoneFileProvider {

    @Override
    public void request(VoiceTarget target) {
        // 접견과 한 배치로 돌므로 건마다 수신 대기(300초)까지 끌지 않고 바로 실패로 남긴다 — 원본은 보존돼 긴급 재처리로 다시 돈다
        throw new IllegalStateException(SPEC_PENDING);
    }

    /** 스펙 미확정 안내 — 실패 사유(ERR_STACK)에 그대로 남는다. */
    static final String SPEC_PENDING = "전화 파일 연계 스펙 미확정 — ESB 전화 프로바이더 요청 규격 확정 뒤 EsbPhoneFileProvider 를 채운다";

    @Override
    public String mode() {
        return "ESB";
    }
}
