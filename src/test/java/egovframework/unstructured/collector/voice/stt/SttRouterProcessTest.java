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

/** STT 라우터(12-03 · 12-14 MOCK 제거) — 운영은 외부망 제논 전사를 건마다 거부 · PROCESS 는 전사와 WF9 원문서를 함께 돌려준다. 녹음 키 · 교정번호는 지어낸 값이다. */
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
        when(c.mode()).thenReturn("GENON");
        return c;
    }

    private VoiceFile phoneFile() throws Exception {
        Path wav = tmp.resolve("p.wav");
        Files.write(wav, AudioSampleGenerator.sineWav(2, 16_000, 440d));
        VoiceTarget t = new VoiceTarget(VoiceKind.PHONE, "2026000456", "VRFC0000000009", null, false, "K", "/v/p",
                "p.wav", null, LocalDateTime.of(2026, 11, 16, 14, 5, 7));
        return new VoiceFile(t, wav, Files.size(wav), "wav", true);
    }

    @Test
    @DisplayName("같은 모드 구현이 둘이면 먼저 정렬된 것을 쓴다 · GENON 은 원문서 없음 · 온프레미스 주소면 운영도 통과")
    void firstImplWinsPerMode() throws Exception {
        GenonSttClient g = genon(GenonSttProperties.Mode.REST, "http://10.0.0.1", "", false, om);
        SttClient first = mockStt();
        VoiceFile f = phoneFile();

        SttRouter prod = router(SttMode.GENON, g, first, "prod");
        assertThat(prod.processed(f)).as("PROCESS 가 아니면 원문서 없음").isNull();
        prod.transcribe(f);
        verify(first).transcribe(f);
    }

    @Test
    @DisplayName("운영 — 외부망 genon.ai 실호출은 원본 음성이 나가므로 거부 · 온프레미스 주소는 통과 조건")
    void prodRefusesExternalHost() throws Exception {
        GenonSttClient ext = genon(GenonSttProperties.Mode.REST,
                "https://genos.genon.ai/api/gateway/code_serving/1007/11516", "test-key", true, om);
        assertThat(ext.externalHost()).isTrue();
        SttRouter prod = router(SttMode.PROCESS, ext, mockStt(), "prod");
        assertThat(prod.externalNow()).isTrue();
        VoiceFile f = phoneFile();
        assertThatThrownBy(() -> prod.processed(f)).hasMessage(SttRouter.EXTERNAL_REFUSED);
        assertThatThrownBy(() -> prod.transcribe(f)).hasMessage(SttRouter.EXTERNAL_REFUSED);

        GenonSttClient onPrem = genon(GenonSttProperties.Mode.REST, "http://stt-process.kcais.svc:8080", "", false, om);
        assertThat(onPrem.externalHost()).isFalse();
        SttRouter ok = router(SttMode.PROCESS, onPrem, mockStt(), "prod");
        assertThat(ok.externalNow()).isFalse();
    }

    @Test
    @DisplayName("키 — 기본은 REST 에 키 필수 · require-key=false 면 키 없이 부를 수 있다(온프레미스)")
    void requireKeySwitch() {
        assertThat(genon(GenonSttProperties.Mode.REST, "http://10.0.0.1", "", true, om).keyMissing()).isTrue();
        assertThat(genon(GenonSttProperties.Mode.REST, "http://10.0.0.1", "", false, om).keyMissing()).isFalse();
        assertThat(genon(GenonSttProperties.Mode.REST, "http://10.0.0.1", "k", true, om).keyMissing()).isFalse();
    }

    @Test
    @DisplayName("개발 · PROCESS — 전사 + 원문서 · 요청에는 무작위 contact_id · 전화 · 발생 일시만(녹음 키 · 교정번호 없음)")
    void devProcessReturnsDocument() throws Exception {
        com.sun.net.httpserver.HttpServer server = com.sun.net.httpserver.HttpServer.create(
                new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        java.util.concurrent.atomic.AtomicReference<String> sent = new java.util.concurrent.atomic.AtomicReference<>();
        server.createContext("/audio/process", ex -> {
            sent.set(new String(ex.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
            byte[] b = """
                    {"function":"contact_risk_analysis","input":{"contact_records":[{"contact_id":"C-x"}],
                     "speech_results":[{"segments":[{"start_ms":0,"end_ms":1000,"text":"가상 응답"}]}]}}"""
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        server.start();
        try {
            GenonSttClient g = genon(GenonSttProperties.Mode.REST, "http://127.0.0.1:" + server.getAddress().getPort(), "", false, om);
            SttRouter dev = router(SttMode.PROCESS, g, mockStt(), "local");
            VoiceFile f = phoneFile();

            ProcessSttClient.Processed p = dev.processed(f);
            assertThat(p).isNotNull();
            assertThat(p.contactId()).startsWith("C-").hasSize(34);
            assertThat(p.stt().engine()).isEqualTo("PROCESS");
            assertThat(p.stt().isEmpty()).isFalse();
            assertThat(p.toString()).doesNotContain("speech_results");
            assertThat(p.document().path("function").asText()).isEqualTo("contact_risk_analysis");

            assertThat(sent.get()).contains(p.contactId()).contains("전화").contains("2026-11-16T14:05:07")
                    .doesNotContain("VRFC0000000009").doesNotContain("2026000456");
            assertThat(router(SttMode.GENON, g, mockStt(), "local").processed(f)).as("PROCESS 아님").isNull();
        } finally {
            server.stop(0);
        }
    }
}
