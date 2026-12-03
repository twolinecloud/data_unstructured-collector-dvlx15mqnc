package egovframework.unstructured.collector.voice.risk;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import egovframework.unstructured.collector.common.transfer.AgentConnectorClient;
import egovframework.unstructured.collector.common.transfer.AgentConnectorProperties;
import lombok.extern.log4j.Log4j2;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;

import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.function.Supplier;

/** 커넥터 {@code POST /api/v1/deid/speech-results} — 온프레미스 전처리 원문서를 구조 그대로 가린 문서로 받는다(토큰 사전은 받지 않고 버린다 · 11-27 복원 없음). */
@Log4j2
@Component
public class SpeechResultsDeidClient {

    private final ObjectMapper om;
    private final Supplier<String> baseUrl;
    private final Supplier<Boolean> mock;
    private final String path;
    private final RestTemplate rest;

    @Autowired
    public SpeechResultsDeidClient(AgentConnectorClient connector, AgentConnectorProperties connectorProps,
                                   RiskWf9Properties props, ObjectMapper objectMapper) {
        this(objectMapper, connectorProps::baseUrl,
                () -> connector.effectiveMode() == AgentConnectorProperties.Mode.MOCK,
                props.deidPath(), connectorProps.connectTimeoutMs(), props.deidTimeoutSec());
    }

    SpeechResultsDeidClient(ObjectMapper om, Supplier<String> baseUrl, Supplier<Boolean> mock, String path,
                            int connectTimeoutMs, int readTimeoutSec) {
        this.om = om;
        this.baseUrl = baseUrl;
        this.mock = mock;
        this.path = path == null || path.isBlank() ? "/api/v1/deid/speech-results" : path.strip();
        JdkClientHttpRequestFactory f = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(Math.max(500, connectTimeoutMs))).build());
        f.setReadTimeout(Duration.ofSeconds(Math.max(1, readTimeoutSec)));
        this.rest = new RestTemplate(f);
    }

    /** 부를 수 없는 까닭 — 부를 수 있으면 null. MOCK 전송 모드에는 커넥터가 없다. */
    public String blocker() {
        if (Boolean.TRUE.equals(mock.get())) {
            return "에이전트 커넥터가 MOCK 모드(비식별할 곳이 없다)";
        }
        if (!StringUtils.hasText(baseUrl.get())) {
            return "에이전트 커넥터 주소가 비었다(agent-connector.base-url)";
        }
        return null;
    }

    /**
     * 한 건 비식별 — 가린 문서만 돌려준다.
     *
     * @throws Wf9Failure DEID — 400 · 422(잔존 개인정보) 는 다시 하지 않는다 · 메시지엔 상태 · 규격 코드만(본문 · 원문 없음)
     */
    public JsonNode deidentify(String recFileId, String execId, JsonNode document) {
        String why = blocker();
        if (why != null) {
            throw Wf9Failure.retry(Wf9Failure.Stage.DEID, why);
        }
        ObjectNode body = om.createObjectNode();
        body.put("recFileId", recFileId);
        body.put("execId", execId);
        body.set("document", document);
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        h.setAccept(List.of(MediaType.APPLICATION_JSON));
        String url = baseUrl.get().strip().replaceAll("/+$", "") + path;
        byte[] raw;
        try {
            raw = rest.postForObject(url, new HttpEntity<>(om.writeValueAsBytes(body), h), byte[].class);
        } catch (HttpStatusCodeException e) {
            int s = e.getStatusCode().value();
            String msg = "커넥터 비식별 HTTP " + s + codeOf(e.getResponseBodyAsByteArray());
            if (s == 400 || s == 422) {
                throw Wf9Failure.permanent(Wf9Failure.Stage.DEID, msg);
            }
            throw Wf9Failure.retry(Wf9Failure.Stage.DEID, msg);
        } catch (ResourceAccessException e) {
            Throwable c = e.getCause() == null ? e : e.getCause();
            throw Wf9Failure.retry(Wf9Failure.Stage.DEID, "커넥터 비식별 연결 실패 · 시간 초과 — " + c.getClass().getSimpleName());
        } catch (Exception e) {
            throw Wf9Failure.retry(Wf9Failure.Stage.DEID, "커넥터 비식별 호출 실패 — " + e.getClass().getSimpleName());
        }
        JsonNode r;
        try {
            r = raw == null ? null : om.readTree(raw);
        } catch (Exception e) {
            r = null;
        }
        if (r == null || !r.path("document").isObject()) {
            throw Wf9Failure.retry(Wf9Failure.Stage.DEID, "커넥터 비식별 응답 모양이 다르다(document)");
        }
        return r.get("document");
    }

    /** 규격 본문의 {@code code} 만(예: {@code DEID_RESIDUAL_PII}) — detail · message 는 싣지 않는다. */
    private String codeOf(byte[] body) {
        if (body == null || body.length == 0) {
            return "";
        }
        try {
            JsonNode n = om.readTree(new String(body, StandardCharsets.UTF_8));
            String code = n.path("code").asText("");
            return code.matches("[A-Z][A-Z0-9_]{1,63}") ? " " + code : "";
        } catch (Exception e) {
            return "";
        }
    }
}
