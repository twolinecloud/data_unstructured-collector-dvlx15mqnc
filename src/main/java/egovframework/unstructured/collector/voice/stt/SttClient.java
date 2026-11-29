package egovframework.unstructured.collector.voice.stt;

import egovframework.unstructured.collector.common.model.SttResult;
import egovframework.unstructured.collector.common.model.VoiceFile;

/** 음성을 텍스트로 바꾼다. 엔진은 NPU 서버가 제공한다(2026-09-11 회의 {@code [00:04:24]} "STT로 던지고"). */
public interface SttClient {

    SttResult transcribe(VoiceFile file);

    String mode();
}
