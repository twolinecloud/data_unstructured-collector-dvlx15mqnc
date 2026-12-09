package egovframework.unstructured.collector.voice.transfer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import egovframework.unstructured.collector.common.model.SttResult;
import egovframework.unstructured.collector.common.model.VoiceTarget;
import egovframework.unstructured.collector.common.transfer.AgentConnectorClient;
import egovframework.unstructured.collector.common.transfer.AgentConnectorProperties;
import lombok.extern.log4j.Log4j2;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestTemplate;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 음성 전사 비식별 — STT 를 마친 건마다 에이전트 커넥터 {@code POST /api/v1/pipeline/deident/voice} 를 부른다(T2 DEIDENT). */
@Log4j2
@Component
public class VoiceDeidentClient {

    /** 비식별 결과 — 가린 전문 · 같은 순서로 가린 구간(커넥터가 안 줬으면 null) · 모드 · T5 SEND_ID. */
    public record Result(String text, List<String> segments, String mode, Long sendId, Integer piiItemCnt) {}

    /** 비식별 실패 — 메시지에 전사 내용을 싣지 않는다. */
    public static class DeidentException extends RuntimeException {
        public DeidentException(String message) {
            super(message);
        }

        public DeidentException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private static final Pattern RRN = Pattern.compile("\\d{6}-?[1-4]\\d{6}");
    private static final Pattern PHONE = Pattern.compile("01[016789]-?\\d{3,4}-?\\d{4}");
    /** 잔존 유형 낱말 — 커넥터가 주는 값이지만 사유 문구(T4)에 그대로 들어가므로 모양을 거른다. */
    private static final Pattern RESIDUAL_TYPE = Pattern.compile("[A-Z][A-Z_]{1,19}");

    private final AgentConnectorClient connector;
    private final AgentConnectorProperties props;
    private final ObjectMapper objectMapper;
    private final boolean enabled;
    private final boolean mask;
    private final String path;
    private final RestTemplate rest;

    @Autowired
    public VoiceDeidentClient(AgentConnectorClient connector, AgentConnectorProperties props, ObjectMapper objectMapper,
                              @Value("${agent-connector.voice-deident.enabled:true}") boolean enabled,
                              @Value("${agent-connector.voice-deident.mask:true}") boolean mask,
                              @Value("${agent-connector.voice-deident.path:/api/v1/pipeline/deident/voice}") String path,
                              @Value("${agent-connector.voice-deident.read-timeout-ms:660000}") long readTimeoutMs) {
        this.connector = connector;
        this.props = props;
        this.objectMapper = objectMapper;
        this.enabled = enabled;
        this.mask = mask;
        this.path = path;
        // 커넥터가 AI-R 로 가린다(12-09) — AI-R 관문 대기 + 검출이 커넥터 대기 한도(deid.air.read-timeout-ms 10분)까지 갈 수 있다.
        // 전송 공통 한도(read-timeout-ms 60초)로 먼저 끊으면 커넥터는 끝까지 처리하는데 수집기만 실패로 남는다 → 음성 비식별만 따로 길게
        long readMs = Math.max(Math.max(1000, props.readTimeoutMs()), readTimeoutMs);
        JdkClientHttpRequestFactory f = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(Math.max(500, props.connectTimeoutMs()))).build());
        f.setReadTimeout(Duration.ofMillis(readMs));
        this.rest = new RestTemplate(f);
        log.info("[Deident] 음성 비식별 단계 {} — mask={} 경로={} 대기 한도 {}초", enabled ? "켜짐" : "꺼짐(전사 그대로 전송)",
                mask, path, readMs / 1000);
    }

    /** 시험 — 음성 비식별 대기 한도는 전송 공통 한도 그대로. */
    VoiceDeidentClient(AgentConnectorClient connector, AgentConnectorProperties props, ObjectMapper objectMapper,
                       boolean enabled, boolean mask, String path) {
        this(connector, props, objectMapper, enabled, mask, path, 0L);
    }

    public boolean enabled() {
        return enabled;
    }

    public String mode() {
        if (!enabled) {
            return "OFF";
        }
        return connector.effectiveMode() == AgentConnectorProperties.Mode.MOCK ? "MOCK" : (mask ? "DEIDENT" : "BYPASS");
    }

    /** 한 건 비식별 — ⚠ 실패(DeidentException: 커넥터 오류 · 빈 응답 · 주소 미설정 · 격리)면 호출자는 원문을 보내지 않는다. */
    public Result deident(String execId, VoiceTarget target, String inmatePid, SttResult stt) {
        List<String> segs = stt.hasSegments()
                ? stt.segments().stream().map(SttResult.Segment::text).toList() : null;
        if (connector.effectiveMode() == AgentConnectorProperties.Mode.MOCK) {
            return mockMask(stt.text(), segs);
        }
        if (!StringUtils.hasText(props.baseUrl())) {
            throw new DeidentException("에이전트 커넥터 주소가 비어 있다 — agent-connector.base-url(AGENT_CONNECTOR_BASE_URL)");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("execId", execId);
        body.put("kind", target.kind().name());
        body.put("recFileId", target.idempotencyKey());
        body.put("inmatePid", inmatePid);
        body.put("fileName", target.srcFileName());
        body.put("text", stt.text() == null ? "" : stt.text());
        body.put("deidentEnabled", mask);
        if (segs != null) {
            body.put("segments", segs);
        }
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        h.setAccept(List.of(MediaType.APPLICATION_JSON));
        String url = props.baseUrl().trim().replaceAll("/+$", "") + path;
        JsonNode r;
        try {
            r = rest.postForObject(url, new HttpEntity<>(objectMapper.writeValueAsString(body), h), JsonNode.class);
        } catch (Exception e) {
            // 응답 본문(전사가 섞일 수 있음)을 싣지 않는다 — 예외 종류와 상태만
            String why = e instanceof org.springframework.web.client.HttpStatusCodeException hs
                    ? "HTTP " + hs.getStatusCode().value() : e.getClass().getSimpleName();
            throw new DeidentException("에이전트 커넥터 비식별 호출 실패 — " + why, e);
        }
        return readResponse(r, mask);
    }

    /** 커넥터 응답을 결과로 — 격리면 {@code [RECONCILE]} 예외, 본문이 없으면 '비어 있음' 예외. */
    public static Result readResponse(JsonNode r, boolean mask) {
        if (r != null && r.path("isolated").asBoolean(false)) {
            throw new DeidentException("[RECONCILE] 비식별 후 잔존 개인정보 " + r.path("residualCount").asInt(0)
                    + "건(" + joinTypes(r.path("residualTypes")) + ") — 격리 · 전송 제외");
        }
        if (r == null || !r.hasNonNull("text")) {
            throw new DeidentException("에이전트 커넥터 비식별 응답이 비어 있음");
        }
        List<String> masked = null;
        if (r.path("segments").isArray()) {
            masked = new ArrayList<>();
            for (JsonNode n : r.path("segments")) {
                masked.add(n.isNull() ? null : n.asText());
            }
        }
        return new Result(r.get("text").asText(), masked, r.path("mode").asText(mask ? "DEIDENT" : "BYPASS"),
                r.hasNonNull("sendId") ? r.get("sendId").asLong() : null,
                r.hasNonNull("piiItemCnt") ? r.get("piiItemCnt").asInt() : null);
    }

    /** 잔존 유형을 쉼표로 — 유형 모양(대문자 · 밑줄)만, 최대 6개. 없으면 '유형 미상'. */
    private static String joinTypes(JsonNode types) {
        List<String> out = new ArrayList<>();
        if (types != null && types.isArray()) {
            for (JsonNode t : types) {
                String s = t.asText("");
                if (RESIDUAL_TYPE.matcher(s).matches() && !out.contains(s) && out.size() < 6) {
                    out.add(s);
                }
            }
        }
        return out.isEmpty() ? "유형 미상" : String.join(",", out);
    }

    /** MOCK — 주민번호 · 전화번호 숫자만 별표로(길이 유지). 외부 호출 없음. */
    static Result mockMask(String text, List<String> segs) {
        int[] found = {0};
        String out = maskDigits(text, found);
        List<String> outSegs = null;
        if (segs != null) {
            outSegs = new ArrayList<>(segs.size());
            for (String s : segs) {
                outSegs.add(maskDigits(s, new int[1]));
            }
        }
        return new Result(out, outSegs, "MOCK", null, found[0]);
    }

    private static String maskDigits(String s, int[] count) {
        if (s == null || s.isEmpty()) {
            return s;
        }
        String out = s;
        for (Pattern p : List.of(RRN, PHONE)) {
            Matcher m = p.matcher(out);
            StringBuilder sb = new StringBuilder();
            while (m.find()) {
                count[0]++;
                m.appendReplacement(sb, Matcher.quoteReplacement(m.group().replaceAll("\\d", "*")));
            }
            m.appendTail(sb);
            out = sb.toString();
        }
        return out;
    }
}
