package egovframework.unstructured.collector.voice.risk;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import egovframework.unstructured.collector.common.logging.LogCollectorClient;
import egovframework.unstructured.collector.common.model.VoiceFile;
import egovframework.unstructured.collector.common.model.VoiceTarget;
import egovframework.unstructured.collector.voice.stt.ProcessSttClient;
import egovframework.unstructured.collector.voice.stt.genon.AudioSampleGenerator;
import egovframework.unstructured.collector.voice.stt.genon.GenonSttClient;
import egovframework.unstructured.collector.voice.stt.genon.GenonSttProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static egovframework.unstructured.collector.voice.risk.Wf9TestSupport.OM;
import static egovframework.unstructured.collector.voice.risk.Wf9TestSupport.json;
import static egovframework.unstructured.collector.voice.risk.Wf9TestSupport.masked;
import static egovframework.unstructured.collector.voice.risk.Wf9TestSupport.phone;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 온프레미스 전처리(12-03) — audio/process 원문서를 스풀(processed.json)에 두고 작업자가 커넥터 speech-results 로 가린 뒤 WF9 로 보낸다.
 * 커넥터는 가짜 서버 · 제논 WF9 · 로그 컬렉터는 가짜 객체다. 녹음 키 · 교정번호는 지어낸 값이다.
 */
class Wf9ProcessedFlowTest {

    private static final String REC = "VRFC0000000001";
    private static final String ANSWER = "```json\n{\"findings\":[],\"reviews\":[]}\n```";
    private static final String PROCESS_BODY = """
            {"function":"contact_risk_analysis","input":{"contact_records":[{"contact_id":"C-test","contact_type":"전화","occurred_at":"2026-11-16T15:00:00+09:00"}],
             "speech_results":[{"contact_id":"C-test","segments":[
              {"start_ms":0,"end_ms":750,"segment_id":"SEG-0001","speaker":"UNKNOWN","text":"가상 전처리 첫 구간","words":[]},
              {"start_ms":750,"end_ms":1500,"segment_id":"SEG-0002","speaker":"UNKNOWN","text":"가상 전처리 둘째 구간","words":[]},
              {"start_ms":1500,"end_ms":2250,"segment_id":"SEG-0003","speaker":"UNKNOWN","text":"가상 전처리 셋째 구간","words":[]},
              {"start_ms":2250,"end_ms":3000,"segment_id":"SEG-0004","speaker":"UNKNOWN","text":"가상 전처리 넷째 구간","words":[]}],
              "prosody_events":[],"prosody_status":"skipped_short","audio_events":[],"audio_status":"analyzed","duration_ms":3000}]}}""";

    @TempDir
    Path tmp;

    private HttpServer server;
    private String base;
    private final List<JsonNode> deidBodies = new CopyOnWriteArrayList<>();
    private volatile int deidStatus = 200;
    private final Wf9TestSupport.MutableClock clock = new Wf9TestSupport.MutableClock(Instant.parse("2026-11-16T06:00:00Z"));
    private GenonPortalClient portal;
    private LogCollectorClient lc;

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        // 가짜 커넥터 — 받은 문서의 첫 구간 글을 가린 표시로 바꿔 돌려준다(토큰 사전도 붙인다 · 수집기는 버려야 한다)
        server.createContext("/api/v1/deid/speech-results", ex -> {
            JsonNode body = OM.readTree(ex.getRequestBody().readAllBytes());
            deidBodies.add(body);
            if (deidStatus != 200) {
                json(ex, deidStatus, "{\"status\":" + deidStatus + ",\"code\":\"DEID_RESIDUAL_PII\",\"message\":\"홍길동 잔존\"}");
                return;
            }
            ObjectNode doc = (ObjectNode) body.get("document").deepCopy();
            ((ObjectNode) doc.path("input").path("speech_results").path(0).path("segments").path(0)).put("text", "[MASKED]");
            // 실제 커넥터처럼 통과 키 밖의 코드 칸도 가린다(12-03 개발계 — speaker 가 바뀌어 WF9 입력 규격 위반)
            ObjectNode sr0 = (ObjectNode) doc.path("input").path("speech_results").path(0);
            sr0.put("prosody_status", "***");
            sr0.path("segments").forEach(seg -> ((ObjectNode) seg).put("speaker", "***").put("segment_id", "***"));
            ObjectNode r = OM.createObjectNode();
            r.set("document", doc);
            r.putObject("mapping").put("[NAME_1]", "홍길동");
            json(ex, 200, OM.writeValueAsString(r));
        });
        // 가짜 온프레미스 전처리 — 지어낸 대본 네 구간(3초)을 제논 audio/process 모양으로 돌려준다
        server.createContext("/audio/process", ex -> {
            String req = new String(ex.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.ISO_8859_1);
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("name=\"contact_id\"\r\n\r\n([^\r\n]+)").matcher(req);
            json(ex, 200, PROCESS_BODY.replace("C-test", m.find() ? m.group(1) : "C-test"));   // 실제처럼 보낸 contact_id 를 되돌린다
        });
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
        portal = mock(GenonPortalClient.class);
        when(portal.wf9(anyString())).thenReturn(ANSWER);
        lc = mock(LogCollectorClient.class);
        when(lc.isEnabled()).thenReturn(true);
        when(lc.updatePurge(any(), any(), any())).thenReturn(true);
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    private ProcessSttClient.Processed processed(VoiceTarget t) throws Exception {
        Path wav = tmp.resolve("p.wav");
        Files.write(wav, AudioSampleGenerator.sineWav(3, 16_000, 440d));
        GenonSttClient g = new GenonSttClient(new GenonSttProperties(GenonSttProperties.Mode.REST, base, "",
                "", 10, 5, 20L * 1024 * 1024, 600, 1, 30, 3, 300, 600, 15, false), OM);
        return new ProcessSttClient(g).process(new VoiceFile(t, wav, Files.size(wav), "wav", true));
    }

    private Wf9Spool spool(RiskWf9Properties props) {
        return new Wf9Spool(props, () -> tmp.resolve("spool"), () -> null, clock);
    }

    private SpeechResultsDeidClient deid() {
        return new SpeechResultsDeidClient(OM, () -> base, () -> false, "/api/v1/deid/speech-results", 1000, 5);
    }

    @Test
    @DisplayName("스풀 — 원문서를 processed.json 으로 · contact_id 는 호출 때 준 무작위 ID · 분석 길이 밖 구간은 덜어 낸다(D9)")
    void spoolKeepsProcessedDocument() throws Exception {
        VoiceTarget t = phone(REC);
        ProcessSttClient.Processed p = processed(t);
        Wf9TestSupport.Props props = new Wf9TestSupport.Props();
        props.analyzeMaxSec = 1;
        Wf9Spool s = spool(props.build());

        assertThat(s.offer("E1", t, masked(), Wf9Spool.DEIDENT_MODE, false, p)).isTrue();
        Wf9Spool.Entry e = s.list().get(0);
        assertThat(e.job().docFile()).isEqualTo(Wf9Spool.PROCESSED_FILE);
        assertThat(e.job().contactId()).isEqualTo(p.contactId());
        assertThat(e.job().cutSec()).isEqualTo(1.0);
        String raw = Files.readString(e.dir().resolve(Wf9Spool.PROCESSED_FILE));
        assertThat(raw).doesNotContain(REC).doesNotContain("2026000456");
        JsonNode segs = OM.readTree(raw).path("input").path("speech_results").path(0).path("segments");
        assertThat(segs.size()).isPositive();
        segs.forEach(seg -> assertThat(seg.path("start_ms").asDouble()).isLessThan(1000));
        assertThat(Files.exists(e.dir().resolve(Wf9Spool.DOC_FILE))).isFalse();

        assertThat(s.offer("E2", phone("VRFC0000000002"), masked(), Wf9Spool.DEIDENT_MODE, false, null)).isTrue();
        assertThat(s.list().stream().filter(x -> "VRFC0000000002".equals(x.job().recFileId())).findFirst().orElseThrow()
                .job().docFile()).as("원문서 없으면 텍스트 전용").isEqualTo(Wf9Spool.DOC_FILE);
    }

    @Test
    @DisplayName("작업자 — processed.json 은 커넥터가 가린 문서만 WF9 로 · 토큰 사전은 버린다 · 커넥터에는 녹음 키 · 배치 ID 를 싣는다")
    void pipelineDeidentifiesBeforeWf9() throws Exception {
        VoiceTarget t = phone(REC);
        RiskWf9Properties props = new Wf9TestSupport.Props().build();
        Wf9Spool s = spool(props);
        assertThat(s.offer("E1", t, masked(), Wf9Spool.DEIDENT_MODE, false, processed(t))).isTrue();
        Wf9Spool.Entry e = s.list().get(0);

        RiskWf9Pipeline pipeline = new RiskWf9Pipeline(portal, lc, props, OM, deid());
        pipeline.run(e.job(), e.dir().resolve(e.job().docFile()));

        assertThat(deidBodies).hasSize(1);
        assertThat(deidBodies.get(0).path("recFileId").asText()).isEqualTo(REC);
        assertThat(deidBodies.get(0).path("execId").asText()).isEqualTo("E1");
        ArgumentCaptor<String> sent = ArgumentCaptor.forClass(String.class);
        verify(portal).wf9(sent.capture());
        assertThat(sent.getValue()).contains("[MASKED]").contains(e.job().contactId())
                .doesNotContain("홍길동").doesNotContain("mapping").doesNotContain(REC);
        JsonNode sentSeg = OM.readTree(sent.getValue()).path("input").path("speech_results").path(0);
        assertThat(sentSeg.path("segments").path(0).path("speaker").asText()).as("코드 칸 되돌림").isEqualTo("UNKNOWN");
        assertThat(sentSeg.path("segments").path(0).path("segment_id").asText()).matches("SEG-\\d{4}");
        assertThat(sentSeg.path("prosody_status").asText()).isNotEqualTo("***");
    }

    @Test
    @DisplayName("코드 되돌림 — 정해진 값 · 구간 ID 꼴만 · 개인정보 같은 값은 가린 채 둔다 · 배열 길이가 다르면 손대지 않는다")
    void restoreCodesOnlyAllowedValues() throws Exception {
        JsonNode orig = OM.readTree("""
                {"input":{"speech_results":[{"prosody_status":"analyzed","audio_status":"홍길동",
                 "segments":[{"speaker":"INMATE","segment_id":"SEG-0001","text":"홍길동"},
                             {"speaker":"홍길동","segment_id":"010-1234-5678","text":"x"}],
                 "prosody_events":[{"feature":"pitch","direction":"up"}],
                 "audio_events":[{"event_type":"SIGH"},{"event_type":"DOOR"}]}]}}""");
        JsonNode masked = OM.readTree("""
                {"input":{"speech_results":[{"prosody_status":"***","audio_status":"***",
                 "segments":[{"speaker":"***","segment_id":"***","text":"***"},
                             {"speaker":"***","segment_id":"***","text":"x"}],
                 "prosody_events":[{"feature":"***","direction":"***"}],
                 "audio_events":[{"event_type":"***"}]}]}}""");
        assertThat(Wf9ProcessedDocument.restoreCodes(orig, masked)).isEqualTo(5);
        JsonNode sr = masked.path("input").path("speech_results").path(0);
        assertThat(sr.path("prosody_status").asText()).isEqualTo("analyzed");
        assertThat(sr.path("audio_status").asText()).isEqualTo("***");
        assertThat(sr.path("segments").path(0).path("speaker").asText()).isEqualTo("INMATE");
        assertThat(sr.path("segments").path(0).path("segment_id").asText()).isEqualTo("SEG-0001");
        assertThat(sr.path("segments").path(0).path("text").asText()).isEqualTo("***");
        assertThat(sr.path("segments").path(1).path("speaker").asText()).isEqualTo("***");
        assertThat(sr.path("segments").path(1).path("segment_id").asText()).isEqualTo("***");
        assertThat(sr.path("prosody_events").path(0).path("feature").asText()).isEqualTo("pitch");
        assertThat(sr.path("audio_events").path(0).path("event_type").asText()).as("길이 다름").isEqualTo("***");
    }

    @Test
    @DisplayName("작업자 — 커넥터 422(잔존 개인정보)면 다시 하지 않고 WF9 를 부르지 않는다 · 클라이언트가 없어도 포기")
    void residualStopsBeforeWf9() throws Exception {
        VoiceTarget t = phone(REC);
        RiskWf9Properties props = new Wf9TestSupport.Props().build();
        Wf9Spool s = spool(props);
        assertThat(s.offer("E1", t, masked(), Wf9Spool.DEIDENT_MODE, false, processed(t))).isTrue();
        Wf9Spool.Entry e = s.list().get(0);
        Path doc = e.dir().resolve(e.job().docFile());

        deidStatus = 422;
        RiskWf9Pipeline pipeline = new RiskWf9Pipeline(portal, lc, props, OM, deid());
        assertThatThrownBy(() -> pipeline.run(e.job(), doc)).isInstanceOfSatisfying(Wf9Failure.class, f -> {
            assertThat(f.retryable()).isFalse();
            assertThat(f.stage()).isEqualTo(Wf9Failure.Stage.DEID);
            assertThat(f.getMessage()).contains("422").contains("DEID_RESIDUAL_PII").doesNotContain("홍길동");
        });

        RiskWf9Pipeline noDeid = new RiskWf9Pipeline(portal, lc, props, OM);
        assertThatThrownBy(() -> noDeid.run(e.job(), doc)).isInstanceOfSatisfying(Wf9Failure.class,
                f -> assertThat(f.retryable()).isFalse());
        verify(portal, never()).wf9(anyString());
    }
}
