package egovframework.unstructured.collector.common.sync;

import egovframework.unstructured.collector.common.model.VoiceTarget;

/** 전화 녹음 파일을 우리 수신 디렉터리까지 오게 만든다. */
public interface PhoneFileProvider {

    /** 파일이 오도록 조치한다. 운영에서는 no-op. */
    void request(VoiceTarget target);

    String mode();
}
