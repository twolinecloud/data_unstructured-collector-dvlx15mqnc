package egovframework.unstructured.collector.voice.stt;

import egovframework.unstructured.collector.common.config.VoiceModeState;
import egovframework.unstructured.collector.common.config.VoiceProperties;
import egovframework.unstructured.collector.common.model.SttResult;
import egovframework.unstructured.collector.common.model.VoiceFile;
import egovframework.unstructured.collector.voice.stt.genon.GenonSttClient;
import egovframework.unstructured.collector.voice.stt.genon.GenonSttProperties;
import lombok.extern.log4j.Log4j2;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** STT 라우터 — 재시작 없이 모드를 바꾼다 · 개발 · 로컬이 아니면 가짜 전사(MOCK)를 내지 않는다. */
@Log4j2
@Primary
@Component
public class SttRouter implements SttClient {

    /** 운영에서 가짜 전사를 막을 때의 안내 — 원본 오디오는 보존돼 재처리가 STT 부터 다시 간다. */
    static final String MOCK_REFUSED = "운영 프로필에서는 MOCK STT 로 전사하지 않는다(고정 대본이 실제 건으로 전송 · WF9 에 실리지 않게) — VOICE_STT_MODE · GENON_STT_MODE 확인";

    /** 운영에서 원본 음성을 외부망으로 보내지 않을 때의 안내(11-27 원본 음성 외부 전송 제거와 같은 원칙). */
    static final String EXTERNAL_REFUSED = "운영 프로필에서는 원본 음성을 외부망 제논(genon.ai)으로 보내지 않는다 — GENON_STT_BASE_URL 을 온프레미스 audio/process 주소로";

    private final VoiceModeState state;
    private final Map<String, SttClient> byMode = new HashMap<>();
    private final boolean refuseMock;
    private GenonSttClient genon;
    private ProcessSttClient process;

    public SttRouter(VoiceModeState state, List<SttClient> impls, Environment env) {
        this.state = state;
        for (SttClient impl : impls) {
            if (impl instanceof SttRouter) {
                continue;
            }
            byMode.put(impl.mode(), impl);
            if (impl instanceof GenonSttClient g) {
                genon = g;
            }
            if (impl instanceof ProcessSttClient p) {
                process = p;
            }
        }
        // MockApiBlockFilter 와 같은 기준 — dev · local 이 아니면 운영으로 본다
        this.refuseMock = !env.acceptsProfiles(Profiles.of("dev | local"));
        log.info("[STT] 사용 가능한 구현 — {} · 지금 {}{}", byMode.keySet(), state.stt(),
                refuseMock ? " · 운영 — MOCK 전사 거부" : "");
        if (refuseMock && mockNow()) {
            log.error("[STT] 지금 설정은 가짜 전사(MOCK)다 — 운영에서는 접견 · 전화 건마다 ANALYZE 실패로 남는다 · {}", MOCK_REFUSED);
        }
        if (externalNow()) {
            log.warn("[STT] {} 호출점이 외부망 제논(genon.ai)이다 — 원본 음성이 밖으로 나간다{}", state.stt(),
                    refuseMock ? " · 운영이라 건마다 거부" : " · 개발 · 로컬만 허용");
        }
    }

    @Override
    public SttResult transcribe(VoiceFile file) {
        return pick().transcribe(file);
    }

    /** PROCESS 모드면 전사와 WF9 원문서를 함께, 아니면 null(호출자는 {@link #transcribe} 로 간다). */
    public ProcessSttClient.Processed processed(VoiceFile file) {
        if (process == null || !ProcessSttClient.MODE.equals(state.stt().name())) {
            return null;
        }
        guard();
        return process.process(file);
    }

    @Override
    public String mode() {
        return state.stt().name();
    }

    /** 지금 모드가 가짜 전사를 내는가 — MOCK 이거나 제논 호출이 MOCK 인 GENON · PROCESS. */
    public boolean mockNow() {
        return switch (state.stt()) {
            case MOCK -> true;
            case GENON, PROCESS -> genon == null || genon.callMode() == GenonSttProperties.Mode.MOCK;
            case NPU -> false;
        };
    }

    private SttClient pick() {
        String mode = state.stt().name();
        SttClient impl = byMode.get(mode);
        if (impl == null) {
            throw new IllegalStateException("STT 구현이 없다: " + mode + " (등록: " + byMode.keySet() + ")");
        }
        guard();
        return impl;
    }

    private void guard() {
        if (refuseMock && mockNow()) {
            throw new IllegalStateException(MOCK_REFUSED);
        }
        if (refuseMock && externalNow()) {
            throw new IllegalStateException(EXTERNAL_REFUSED);
        }
    }

    /** 지금 모드가 원본 음성을 외부망 제논으로 보내는가 — GENON · PROCESS 가 genon.ai 로 실호출. */
    public boolean externalNow() {
        return (state.stt() == VoiceProperties.SttMode.GENON || state.stt() == VoiceProperties.SttMode.PROCESS)
                && genon != null && genon.callMode() == GenonSttProperties.Mode.REST && genon.externalHost();
    }
}
