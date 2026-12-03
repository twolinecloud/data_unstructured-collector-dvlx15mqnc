package egovframework.unstructured.collector.voice.stt;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import egovframework.unstructured.collector.common.config.VoiceModeState;
import egovframework.unstructured.collector.common.config.VoiceProperties.SttMode;
import egovframework.unstructured.collector.common.model.VoiceFile;
import egovframework.unstructured.collector.common.model.VoiceKind;
import egovframework.unstructured.collector.common.model.VoiceTarget;
import egovframework.unstructured.collector.voice.stt.genon.AudioSampleGenerator;
import egovframework.unstructured.collector.voice.stt.genon.GenonSttClient;
import egovframework.unstructured.collector.voice.stt.genon.GenonSttProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** STT 라우터(12-03) — 운영은 MOCK · 외부망 제논 전사를 건마다 거부 · PROCESS 는 전사와 WF9 원문서를 함께 돌려준다. 녹음 키 · 교정번호는 지어낸 값이다. */
class SttRouterProcessTest {

    @TempDir
    Path tmp;

    private final ObjectMapper om = new ObjectMapper().findAndRegisterModules();

    private static MockEnvironment env(String profile) {
        MockEnvironment e = new MockEnvironment();
        e.setActiveProfiles(profile);
        return e;
    }

    private static GenonSttClient genon(GenonSttProperties.Mode mode, String baseUrl, String key, boolean requireKey,
                                        ObjectMapper om) {
        return new GenonSttClient(new GenonSttProperties(mode, baseUrl, key, "", 10, 5, 20L * 1024 * 1024, 600, 1, 30, 3,
                300, 600, 15, requireKey), om);
    }

    private static VoiceModeState state(SttMode m) {
        VoiceModeState s = mock(VoiceModeState.class);
        when(s.stt()).thenReturn(m);
        return s;
    }

    private SttRouter router(SttMode m, GenonSttClient g, SttClient mockStt, String profile) {
        return new SttRouter(state(m), List.of(mockStt, g, new ProcessSttClient(g)), env(profile));
    }

    private static SttClient mockStt() {
        SttClient c = mock(SttClient.class);
        when(c.mode()).thenReturn("MOCK");
        return c;
    }

    private VoiceFile phoneFile() throws Exception {
        Path wav = tmp.resolve("p.wav");
        Files.write(wav, AudioSampleGenerator.sineWav(2, 16_000, 440d));
        VoiceTarget t = new VoiceTarget(VoiceKind.PHONE, "2026000456", "VRFC0000000009", null, null, false, "K", "/v/p",
                "p.wav", null, LocalDateTime.of(2026, 11, 16, 14, 5, 7));
        return new VoiceFile(t, wav, Files.size(wav), "wav", true);
    }

    @Test
    @DisplayName("운영 — MOCK 모드 전사는 거부(구현을 부르지 않는다) · 개발은 그대로 부른다")
    void prodRefusesMockMode() throws Exception {
        GenonSttClient g = genon(GenonSttProperties.Mode.MOCK, "http://127.0.0.1:1", "", true, om);
        SttClient m = mockStt();
        VoiceFile f = phoneFile();

        SttRouter prod = router(SttMode.MOCK, g, m, "prod");
        assertThat(prod.mockNow()).isTrue();
        assertThatThrownBy(() -> prod.transcribe(f)).isInstanceOf(IllegalStateException.class)
                .hasMessage(SttRouter.MOCK_REFUSED);
        verify(m, never()).transcribe(f);
        assertThat(prod.processed(f)).as("PROCESS 가 아니면 원문서 없음").isNull();

        SttRouter dev = router(SttMode.MOCK, g, m, "dev");
        dev.transcribe(f);
        verify(m).transcribe(f);
    }

    @Test
    @DisplayName("운영 — 제논 호출이 MOCK 인 PROCESS · GENON 도 가짜 전사라 거부")
    void prodRefusesGenonMockCall() throws Exception {
        GenonSttClient g = genon(GenonSttProperties.Mode.MOCK, "http://127.0.0.1:1", "", true, om);
        VoiceFile f = phoneFile();
        for (SttMode m : List.of(SttMode.PROCESS, SttMode.GENON)) {
            SttRouter prod = router(m, g, mockStt(), "prod");
            assertThat(prod.mockNow()).as(m.name()).isTrue();
            assertThatThrownBy(() -> prod.transcribe(f)).as(m.name()).hasMessage(SttRouter.MOCK_REFUSED);
        }
        assertThatThrownBy(() -> router(SttMode.PROCESS, g, mockStt(), "prod").processed(f))
                .hasMessage(SttRouter.MOCK_REFUSED);
    }

    @Test
    @DisplayName("운영 — 외부망 genon.ai 실호출은 원본 음성이 나가므로 거부 · 온프레미스 주소는 통과 조건")
    void prodRefusesExternalHost() throws Exception {
        GenonSttClient ext = genon(GenonSttProperties.Mode.REST,
                "https://genos.genon.ai/api/gateway/code_serving/1007/9956", "test-key", true, om);
        assertThat(ext.externalHost()).isTrue();
        SttRouter prod = router(SttMode.PROCESS, ext, mockStt(), "prod");
        assertThat(prod.externalNow()).isTrue();
        assertThat(prod.mockNow()).isFalse();
        VoiceFile f = phoneFile();
        assertThatThrownBy(() -> prod.processed(f)).hasMessage(SttRouter.EXTERNAL_REFUSED);
        assertThatThrownBy(() -> prod.transcribe(f)).hasMessage(SttRouter.EXTERNAL_REFUSED);

        GenonSttClient onPrem = genon(GenonSttProperties.Mode.REST, "http://stt-process.kcais.svc:8080", "", false, om);
        assertThat(onPrem.externalHost()).isFalse();
        SttRouter ok = router(SttMode.PROCESS, onPrem, mockStt(), "prod");
        assertThat(ok.externalNow()).isFalse();
        assertThat(ok.mockNow()).isFalse();
    }

    @Test
    @DisplayName("키 — 기본은 REST 에 키 필수 · require-key=false 면 키 없이 부를 수 있다(온프레미스)")
    void requireKeySwitch() {
        assertThat(genon(GenonSttProperties.Mode.REST, "http://10.0.0.1", "", true, om).keyMissing()).isTrue();
        assertThat(genon(GenonSttProperties.Mode.REST, "http://10.0.0.1", "", false, om).keyMissing()).isFalse();
        assertThat(genon(GenonSttProperties.Mode.REST, "http://10.0.0.1", "k", true, om).keyMissing()).isFalse();
    }

    @Test
    @DisplayName("개발 · PROCESS — 전사 + 원문서(무작위 contact_id · 전화 · 발생 일시) · 녹음 키 · 교정번호는 문서에 없다")
    void devProcessReturnsDocument() throws Exception {
        GenonSttClient g = genon(GenonSttProperties.Mode.MOCK, "http://127.0.0.1:1", "", true, om);
        SttRouter dev = router(SttMode.PROCESS, g, mockStt(), "local");
        VoiceFile f = phoneFile();

        ProcessSttClient.Processed p = dev.processed(f);
        assertThat(p).isNotNull();
        assertThat(p.contactId()).startsWith("C-").hasSize(34);
        assertThat(p.stt().engine()).isEqualTo("PROCESS(MOCK)");
        assertThat(p.stt().isEmpty()).isFalse();
        assertThat(p.toString()).doesNotContain("speech_results");

        JsonNode doc = p.document();
        assertThat(doc.path("function").asText()).isEqualTo("contact_risk_analysis");
        JsonNode rec = doc.path("input").path("contact_records").path(0);
        assertThat(rec.path("contact_id").asText()).isEqualTo(p.contactId());
        assertThat(rec.path("contact_type").asText()).isEqualTo("전화");
        assertThat(rec.path("occurred_at").asText()).startsWith("2026-11-16T14:05:07");
        assertThat(doc.path("input").path("speech_results").isArray()).isTrue();
        String raw = om.writeValueAsString(doc);
        assertThat(raw).doesNotContain("VRFC0000000009").doesNotContain("2026000456");

        assertThat(router(SttMode.MOCK, g, mockStt(), "local").processed(f)).as("PROCESS 아님").isNull();
    }
}
