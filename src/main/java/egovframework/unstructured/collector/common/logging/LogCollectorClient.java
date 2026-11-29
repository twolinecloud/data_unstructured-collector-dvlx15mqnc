package egovframework.unstructured.collector.common.logging;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestTemplate;

import java.net.http.HttpClient;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 로그 컬렉터 REST 클라이언트 — 수집 이력을 API 로 적재한다. */
@Log4j2
@Component
@RequiredArgsConstructor
public class LogCollectorClient {

    private final ObjectMapper objectMapper;
    private final egovframework.unstructured.collector.common.config.DeployEnvPreset env;

    private RestTemplate restTemplate;

    @Value("${log-collector.connect-timeout-sec:5}")
    private int connectTimeoutSec;

    @Value("${log-collector.read-timeout-sec:30}")
    private int readTimeoutSec;

    /** context-path({@code /logc})까지 포함해서 주입한다. 예) {@code http://log-collector-a2z96kgyrm:8080/logc} */
    @Value("${log-collector.base-url:}")
    private String baseUrl;

    @Value("${log-collector.enabled:false}")
    private boolean enabled;

    @Value("${log-collector.auth-token:}")
    private String authToken;

    @PostConstruct
    void init() {
        // 설정(log-collector.base-url / LOG_COLLECTOR_BASE_URL)이 비면 환경 프리셋 — 로컬 8090 · K8s 컬렉터 서비스명
        if (!StringUtils.hasText(baseUrl)) {
            baseUrl = env.logCollectorBaseUrl();
        }
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(connectTimeoutSec)).build());
        factory.setReadTimeout(Duration.ofSeconds(readTimeoutSec));
        RestTemplate rt = new RestTemplate(factory);
        rt.getMessageConverters().removeIf(MappingJackson2HttpMessageConverter.class::isInstance);
        rt.getMessageConverters().add(new MappingJackson2HttpMessageConverter(objectMapper));
        this.restTemplate = rt;
        if (isEnabled()) {
            log.info("[LogCollector] 이력 적재 활성 — base={}", baseUrl);
        } else {
            log.info("[LogCollector] 이력 적재 비활성(enabled={}, base-url={}) — 콘솔 이력만 남긴다",
                    enabled, StringUtils.hasText(baseUrl) ? baseUrl : "(미설정)");
        }
    }

    public boolean isEnabled() {
        return enabled && StringUtils.hasText(baseUrl);
    }

    public String baseUrl() {
        return baseUrl;
    }

    // ── T1 배치 ────────────────────────────────────────────────────────────

    /** T1 배치를 생성하고 컬렉터가 채번한 EXEC_ID 를 돌려준다(중앙 채번). */
    public String createBatch(String jobId, String dataTypeCd, String execTypeCd, String triggerBy) {
        return createBatch(jobId, dataTypeCd, execTypeCd, triggerBy, null, null);
    }

    /** T1 을 연다 — 훑을 구간({@code target_from_dtm}·{@code target_to_dtm})까지 남긴다. */
    public String createBatch(String jobId, String dataTypeCd, String execTypeCd, String triggerBy,
                              LocalDateTime targetFrom, LocalDateTime targetTo) {
        return createBatch(jobId, null, dataTypeCd, execTypeCd, triggerBy, targetFrom, targetTo);
    }

    /** 배치 생성(작업명 지정) — 컬렉터 {@code JobId} 에 없는 작업(예 {@code IMAGE_COLLECT})은 {@code JOB_NM} 을 줘야 이름이 적힌다. */
    public String createBatch(String jobId, String jobNm, String dataTypeCd, String execTypeCd, String triggerBy,
                              LocalDateTime targetFrom, LocalDateTime targetTo) {
        if (!isEnabled()) {
            return null;
        }
        JsonNode result = exchange(HttpMethod.POST, url("/api/v1/logs/batches"),
                new BatchCreateReq(jobId, jobNm, dataTypeCd,
                        targetFrom == null ? null : targetFrom.withNano(0),
                        targetTo == null ? null : targetTo.withNano(0),
                        execTypeCd, LocalDateTime.now().withNano(0), triggerBy));
        return (result == null || result.path("execId").isMissingNode())
                ? null : result.path("execId").asText(null);
    }

    /** 긴급 재처리 — 원배치를 같은 EXEC_ID 로 다시 연다({@code POST /api/v1/logs/batches/{execId}/reopen} · 로그 컬렉터 2026-10-01). */
    public boolean reopenBatch(String execId, String triggerBy, LocalDateTime targetFrom, LocalDateTime targetTo) {
        return reopenBatch(execId, triggerBy, targetFrom, targetTo, null);
    }

    /** 긴급 재처리 — {@code fromStep} 단계부터 다시 연다. */
    public boolean reopenBatch(String execId, String triggerBy, LocalDateTime targetFrom, LocalDateTime targetTo,
                               String fromStep) {
        if (!isEnabled() || !StringUtils.hasText(execId)) {
            return false;
        }
        String path = "/api/v1/logs/batches/" + execId.trim() + "/reopen"
                + (StringUtils.hasText(fromStep) ? "?fromStep=" + fromStep.trim() : "");
        JsonNode r = exchange(HttpMethod.POST, url(path),
                new BatchCreateReq(null, null, null,
                        targetFrom == null ? null : targetFrom.withNano(0),
                        targetTo == null ? null : targetTo.withNano(0),
                        null, LocalDateTime.now().withNano(0), triggerBy));
        return r != null;
    }

    /** 재처리 체인의 배치 한 건 — 실패/부분성공/취소 · 훑은 구간. */
    public record ChainBatch(
            String execId,
            String execStsCd,
            String jobId,
            String jobNm,
            LocalDateTime startDtm,
            LocalDateTime targetFrom,
            LocalDateTime targetTo,
            String sendStsCd           // 전송(SEND) 단계 상태 — 미완료 체인({@link #pendingChain})만 채운다
    ) {

        public ChainBatch(String execId, String execStsCd, String jobId, String jobNm, LocalDateTime startDtm,
                          LocalDateTime targetFrom, LocalDateTime targetTo) {
            this(execId, execStsCd, jobId, jobNm, startDtm, targetFrom, targetTo, null);
        }
    }

    /** 재처리 체인 — 지정 배치와 같은 데이터유형 · 같은 작업의 실패/부분성공/취소 배치, 오래된 순 ({@code GET /api/v1/logs/batches/{execId}/failed-chain?all=}). */
    public List<ChainBatch> failedChain(String execId, boolean all) {
        if (!isEnabled() || !StringUtils.hasText(execId)) {
            return null;
        }
        return chain(url("/api/v1/logs/batches/" + execId.trim() + "/failed-chain?all=" + all));
    }

    // 전송 체인(basis=SEND) 조회는 **쓰지 않는다**.

    /** 미완료 체인(긴급 재처리 · 음성). */
    public List<ChainBatch> pendingChain(String execId) {
        if (!isEnabled() || !StringUtils.hasText(execId)) {
            return null;
        }
        return chain(url("/api/v1/logs/batches/" + execId.trim() + "/failed-chain?all=false&basis=PENDING"));
    }

    private List<ChainBatch> chain(String url) {
        JsonNode r = exchange(HttpMethod.GET, url, null);
        if (r == null || !r.isArray()) {
            return null;
        }
        List<ChainBatch> out = new ArrayList<>();
        r.forEach(n -> out.add(new ChainBatch(n.path("execId").asText(null), n.path("execStsCd").asText(null),
                n.path("jobId").asText(null), n.path("jobNm").asText(null), dtm(n, "startDtm"),
                dtm(n, "targetFromDtm"), dtm(n, "targetToDtm"), n.path("sendStsCd").asText(null))));
        return out;
    }

    private static LocalDateTime dtm(JsonNode n, String f) {
        JsonNode v = n.path(f);
        if (v.isMissingNode() || v.isNull() || v.asText().isBlank()) {
            return null;
        }
        try {
            return LocalDateTime.parse(v.asText().trim().replace(' ', 'T'));
        } catch (java.time.format.DateTimeParseException e) {
            return null;
        }
    }

    /** T4 상태별 건수 — {@code GET …/file-procs} 의 {@code byStatus}. */
    public Map<String, Long> fileStatusCounts(String execId) {
        JsonNode r = fileProcs(execId, 1);
        if (r == null || !r.path("byStatus").isObject()) {
            return null;
        }
        Map<String, Long> m = new java.util.LinkedHashMap<>();
        r.path("byStatus").fields().forEachRemaining(e -> m.put(e.getKey(), e.getValue().asLong()));
        return m;
    }

    /** T1 배치를 종료 상태로 갱신한다(C04: SUCCESS/FAIL/PARTIAL 등). */
    public void finishBatch(String execId, String execStsCd, Integer elapsedSec,
                            Long targetCnt, Long successCnt, Long failCnt, String errMsg) {
        if (!isEnabled() || !StringUtils.hasText(execId)) {
            return;
        }
        exchange(HttpMethod.PATCH, url("/api/v1/logs/batches/" + execId),
                new BatchFinishReq(execStsCd, LocalDateTime.now().withNano(0), elapsedSec,
                        targetCnt, successCnt, failCnt,
                        errMsg == null ? null : errTypeOf(errMsg), null, errMsg, errMsg));
    }

    /** {@code [CODE] 상세} 의 CODE 가 C12 값이면 그것, 아니면 DATA. */
    static String errTypeOf(String errStack) {
        if (errStack == null) {
            return null;
        }
        String s = errStack.strip();
        if (s.startsWith("[")) {
            int end = s.indexOf(']');
            if (end > 1) {
                String code = s.substring(1, end).trim().toUpperCase();
                if (List.of("CONNECTION", "TIMEOUT", "DATA", "SYSTEM", "RECONCILE").contains(code)) {
                    return code;
                }
            }
        }
        return "DATA";
    }

    // ── T2 단계 ────────────────────────────────────────────────────────────

    /** T2 단계를 생성한다(상태 RUNNING) — {@code POST /api/v1/logs/batches/{execId}/steps}. */
    public String createStep(String execId, Short stepSeq, String stepTypeCd) {
        if (!isEnabled() || !StringUtils.hasText(execId)) {
            return null;
        }
        JsonNode result = exchange(HttpMethod.POST, url("/api/v1/logs/batches/" + execId + "/steps"),
                new StepCreateReq(stepSeq, stepTypeCd, LocalDateTime.now().withNano(0)));
        return (result == null || result.path("stepLogId").isMissingNode())
                ? null : result.path("stepLogId").asText(null);
    }

    public void finishStep(String stepLogId, String stepStsCd, Integer elapsedSec,
                           Long inCnt, Long outCnt, Long errCnt, String errStack) {
        if (!isEnabled() || !StringUtils.hasText(stepLogId)) {
            return;
        }
        exchange(HttpMethod.PATCH, url("/api/v1/logs/steps/" + stepLogId),
                new StepFinishReq(stepStsCd, LocalDateTime.now().withNano(0), elapsedSec,
                        inCnt, outCnt, errCnt, errStack));
    }

    // ── T4 음성 파일 처리 이력 ──────────────────────────────────────────────

    /** T4({@code TB_FILE_PROC_LOG}) 를 bulk 적재한다 — 파일 1건 = 1행. */
    public List<String> createFileProcs(String execId, List<FileProcReq> rows) {
        if (!isEnabled() || rows == null || rows.isEmpty()) {
            return List.of();
        }
        JsonNode result = exchange(HttpMethod.POST,
                url("/api/v1/logs/batches/" + execId + "/file-procs"), rows);
        List<String> ids = new ArrayList<>();
        if (result != null && result.path("ids").isArray()) {
            result.path("ids").forEach(n -> ids.add(n.asText()));
        }
        return ids;
    }

    // ── T8 비식별 처리 결과 상세 ────────────────────────────────────────────

    /** T8({@code TB_DEIDENT_RESULT_DETAIL}) 다시 집계 — {@code PUT /api/v1/logs/batches/{execId}/deident-details}. */
    public int rebuildDeidentDetails(String execId) {
        if (!isEnabled() || !StringUtils.hasText(execId)) {
            return -1;
        }
        JsonNode r = exchange(HttpMethod.PUT, url("/api/v1/logs/batches/" + execId.trim() + "/deident-details"), Map.of());
        return r != null && r.path("ids").isArray() ? r.path("ids").size() : -1;
    }

    /** 배치 상세(T1 + 단계 + 하위 집계) 조회 — 멱등 판정·정합성 대사의 근거. */
    public JsonNode getBatchDetail(String execId) {
        if (!isEnabled() || !StringUtils.hasText(execId)) {
            return null;
        }
        return exchange(HttpMethod.GET, url("/api/v1/logs/batches/" + execId), null);
    }

    /** 컬렉터의 테스트 데이터 연쇄 삭제를 호출한다 — {@code DELETE /api/v1/logs/test-data}. */
    /** T4 행 — 파일마다 상태와 끝난 단계({@code step_type_cd} · C05 한글명). */
    public JsonNode fileProcs(String execId, int limit) {
        if (!isEnabled() || execId == null || execId.isBlank()) {
            return null;
        }
        return exchange(HttpMethod.GET, url("/api/v1/logs/batches/" + execId.trim() + "/file-procs?limit=" + limit), null);
    }

    /** 배치 상세 — T1 + T2 + 하위 집계(T4·T5 건수·상태별). */
    public JsonNode batchDetail(String execId) {
        if (!isEnabled() || execId == null || execId.isBlank()) {
            return null;
        }
        return exchange(HttpMethod.GET, url("/api/v1/logs/batches/" + execId.trim()), null);
    }

    /** 배치 상세 — 관리 화면 요청의 계획 단계(긴급 재처리 · 클라우드 전송)용. */
    public JsonNode findBatchDetail(String execId) {
        if (!isEnabled() || execId == null || execId.isBlank()) {
            return null;
        }
        String u = url("/api/v1/logs/batches/" + execId.trim());
        try {
            return exchangeStrict(HttpMethod.GET, u, null);
        } catch (org.springframework.web.client.HttpClientErrorException.NotFound e) {
            return null;
        } catch (RuntimeException e) {
            log.warn("[LogCollector] 배치 상세를 읽지 못함: GET {} — {}", u, e.getMessage());
            throw new UnavailableException("GET " + u + " — " + e.getMessage(), e);
        }
    }

    /** 로그 컬렉터를 읽지 못함 — '없음'(null)과 구분한다({@link #findBatchDetail}). */
    public static class UnavailableException extends RuntimeException {
        public UnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** [바로 실행] 워터마크 — 이 작업의 SUCCESS 배치가 훑은 구간의 끝 중 가장 늦은 것. */
    public Watermark watermark(String dataTypeCd, String jobId) {
        if (!isEnabled()) {
            return null;
        }
        String q = "/api/v1/logs/batches/watermark?dataTypeCd=" + dataTypeCd
                + (jobId == null || jobId.isBlank() ? "" : "&jobId=" + jobId);
        JsonNode r = exchange(HttpMethod.GET, url(q), null);
        if (r == null || r.path("watermark").isNull() || r.path("watermark").isMissingNode()) {
            return null;
        }
        try {
            return new Watermark(parseDtm(r.path("watermark").asText()), r.path("execId").asText(null));
        } catch (RuntimeException e) {
            log.warn("[LogCollector] 워터마크 형식을 읽지 못했다 — {} ({})", r.path("watermark"), e.getMessage());
            return null;
        }
    }

    /** 컬렉터가 돌려주는 시각을 이 서버의 벽시계로 읽는다. */
    static LocalDateTime parseDtm(String v) {
        java.time.ZoneId here = java.time.ZoneId.systemDefault();
        if (v.matches("\\d{10,}")) {
            return LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(Long.parseLong(v)), here);
        }
        String s = v.trim().replace(' ', 'T');
        if (s.endsWith("Z") || s.matches(".*[+-]\\d{2}:?\\d{2}$")) {
            return java.time.OffsetDateTime.parse(s.matches(".*[+-]\\d{4}$")
                            ? s.substring(0, s.length() - 2) + ":" + s.substring(s.length() - 2) : s)
                    .atZoneSameInstant(here).toLocalDateTime().withNano(0);
        }
        return LocalDateTime.parse(s).withNano(0);
    }

    /** 워터마크 한 건 — 그 시각과, 그 시각을 남긴 배치. */
    public record Watermark(LocalDateTime at, String execId) {}

    public JsonNode deleteTestData() {
        if (!isEnabled()) {
            return null;
        }
        return exchange(HttpMethod.DELETE, url("/api/v1/logs/test-data"), null);
    }

    /** 배치 목록 첫 페이지 — {@code GET /api/v1/logs/batches?dataTypeCd=&stsCd=&page=0&size=}(최신순 · 크기 상한 200). */
    public JsonNode listBatches(String dataTypeCd, String stsCds, int size) {
        if (!isEnabled()) {
            return null;
        }
        JsonNode r = exchange(HttpMethod.GET, url("/api/v1/logs/batches?dataTypeCd=" + dataTypeCd + "&stsCd=" + stsCds
                + "&page=0&size=" + Math.max(1, Math.min(200, size))), null);
        return r == null || !r.path("content").isArray() ? null : r.path("content");
    }

    /** 비정형 더미 배치 정리 — {@code POST /api/v1/logs/dummy-batches/delete {execIds}}(로그 컬렉터 2026-10-16). */
    public JsonNode deleteDummyBatches(List<String> execIds) {
        if (!isEnabled()) {
            return null;
        }
        return exchange(HttpMethod.POST, url("/api/v1/logs/dummy-batches/delete"), Map.of("execIds", execIds));
    }

    /** T2 SEND 전송 시작 — 커넥터 관리자 트리거가 보내기 직전에 하는 것과 같은 조건부 UPDATE ({@code POST …/steps/send/claim} · 대기 · 재시도 대상 → RUNNING, 종료 · 출력/오류 건수 비움). */
    public String claimSendStep(String execId) {
        if (!isEnabled() || !StringUtils.hasText(execId)) {
            return null;
        }
        JsonNode r = exchange(HttpMethod.POST, url("/api/v1/logs/batches/" + execId.trim() + "/steps/send/claim"), null);
        return r == null || !r.hasNonNull("stepLogId") ? null : r.path("stepLogId").asText();
    }

    // ── 접견·전화 주요사항(제논 WF9) ──────────────────────────────────────────

    /** 녹음파일 하나의 주요사항을 통째로 바꾼다 — {@code PUT /api/v1/logs/contact-risk-signals/{recFileId}}(로그 컬렉터 V4). */
    public int replaceContactRiskSignals(String recFileId, ContactRiskReplaceReq req) {
        if (!isEnabled()) {
            throw new UnavailableException("로그 컬렉터 미연동(log-collector.enabled · base-url)", null);
        }
        String u = url("/api/v1/logs/contact-risk-signals/"
                + org.springframework.web.util.UriUtils.encodePathSegment(recFileId.strip(), java.nio.charset.StandardCharsets.UTF_8));
        try {
            return exchangeStrict(HttpMethod.PUT, u, req).path("inserted").asInt(0);
        } catch (org.springframework.web.client.HttpStatusCodeException e) {
            int s = e.getStatusCode().value();
            if (s == 400) {
                throw new RejectedException("주요사항 적재 거절 — HTTP 400", e);
            }
            throw new UnavailableException("주요사항 적재 실패 — HTTP " + s, e);
        } catch (RuntimeException e) {
            throw new UnavailableException("주요사항 적재 실패 — " + e.getClass().getSimpleName(), e);
        }
    }

    // ── T1 폐기 상태 — 제논 비저장 엔드포인트(WF9) ───────────────────────────────

    /** T1 폐기 상태 코드(C04) — 폐기 완료. */
    public static final String PURGE_SUCCESS = "SUCCESS";

    /** T1 폐기 상태를 쓴다 — 정상 응답이면 콜백을 기다리지 않고 바로 폐기 완료로 적고, 실패해도 예외를 던지지 않는다. */
    public boolean updatePurge(String execId, String purgeStsCd, LocalDateTime purgeDtm) {
        if (!isEnabled() || !StringUtils.hasText(execId)) {
            return false;
        }
        String u = url("/api/v1/logs/batches/"
                + org.springframework.web.util.UriUtils.encodePathSegment(execId.strip(), java.nio.charset.StandardCharsets.UTF_8)
                + "/purge-status");
        return exchange(HttpMethod.POST, u, new PurgeStatusReq(purgeStsCd, purgeDtm)) != null;
    }

    /** 로그 컬렉터가 요청을 거절함(400) — 다시 보내도 같다. */
    public static class RejectedException extends RuntimeException {
        public RejectedException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    // ── 내부 ───────────────────────────────────────────────────────────────

    private String url(String path) {
        String base = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        return base + path;
    }

    /** 컬렉터 호출 공통부. 응답 봉투 {@code {success, code, result}} 에서 {@code result} 만 반환한다. */
    private JsonNode exchange(HttpMethod method, String url, Object body) {
        try {
            return exchangeStrict(method, url, body);
        } catch (Exception e) {
            log.warn("[LogCollector] 호출 실패(수집은 계속 진행): {} {} — {}", method, url, e.getMessage());
            return null;
        }
    }

    /** {@link #exchange} 와 같되 실패를 예외로 돌려준다. */
    private JsonNode exchangeStrict(HttpMethod method, String url, Object body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setAccept(List.of(MediaType.APPLICATION_JSON));
        if (StringUtils.hasText(authToken)) {
            headers.setBearerAuth(authToken);
        }
        ResponseEntity<JsonNode> res = restTemplate.exchange(
                java.net.URI.create(url), method, new HttpEntity<>(body, headers), JsonNode.class);
        JsonNode env = res.getBody();
        if (env == null) {
            throw new IllegalStateException("빈 응답");
        }
        if (env.hasNonNull("success") && !env.path("success").asBoolean()) {
            throw new IllegalStateException("실패 응답 — " + env.path("message").asText(env.path("error_message").asText("")));
        }
        return env.path("result");
    }

    // ── 요청 DTO ───────────────────────────────────────────────────────────

    public record BatchCreateReq(String jobId, String jobNm, String dataTypeCd,
                                 LocalDateTime targetFromDtm, LocalDateTime targetToDtm,
                                 String execTypeCd, LocalDateTime startDtm, String triggerBy) {}

    public record BatchFinishReq(String execStsCd, LocalDateTime endDtm, Integer elapsedSec,
                                 Long targetCnt, Long successCnt, Long failCnt,
                                 String errTypeCd, String errCd, String errMsg, String errStack) {}

    public record StepCreateReq(Short stepSeq, String stepTypeCd, LocalDateTime startDtm) {}

    public record StepFinishReq(String stepStsCd, LocalDateTime endDtm, Integer elapsedSec,
                                Long inCnt, Long outCnt, Long errCnt, String errStack) {}

    /** T1 폐기 상태 — 로그 컬렉터 {@code LogDto.PurgeStatusReq} 와 필드명이 같아야 한다. */
    public record PurgeStatusReq(
            String purgeStsCd,       // C04 — {@link #PURGE_SUCCESS}
            LocalDateTime purgeDtm   // 폐기 일시(KST · 초까지)
    ) {}

    /** T4 적재 요청 1건 — 컬렉터 {@code LogDto.FileProcReq} 와 필드명이 같아야 한다. */
    public record FileProcReq(
            String recFileId,   // 보라미 녹취 식별자 — 접견 {@code TARE_FILE_NO}, 전화 {@code VRFC_ESTL_ID} (= 멱등 키)
            String filePath,    // 보라미 쪽 원본 경로({@code TARE_FLPTH_NM} / {@code TELP_RECRD_FLPTH_NM})
            String fileNm,      // 원본 파일명
            String inmatePid,   // 비식별 수용자ID
            Long fileSize,      // byte
            String procStsCd,   // C04 — SUCCESS / FAIL
            String errStack,    // 실패 사유, 컬렉터 표준 {@code [코드] 상세} 한 줄({@link #errStackOf})
            String stepTypeCd   // 그 파일이 끝난 단계(C05 비정형 3단계) — 실패면 실패한 단계, 성공이면 {@code SEND}
    ) {

        /** 코드를 달고 온 사유 — {@code [예외이름: ][C12코드] 상세}. */
        private static final java.util.regex.Pattern TAGGED_REASON = java.util.regex.Pattern.compile(
                "^((?:[\\w.$]+: )?)\\[(CONNECTION|TIMEOUT|DATA|SYSTEM|RECONCILE)]\\s*(.*)$",
                java.util.regex.Pattern.DOTALL);

        /** 단계 없이 — 종전 시그니처. */
        public FileProcReq(String recFileId, String filePath, String fileNm, String inmatePid,
                           Long fileSize, String procStsCd, String errStack) {
            this(recFileId, filePath, fileNm, inmatePid, fileSize, procStsCd, errStack, null);
        }

        /** 실패 사유를 {@code [코드] [단계] 상세} 로 — T4 단계 컬럼(V16 step_type_cd)과 함께 ERR_STACK 만 봐도 실패 단계를 알 수 있게(V16 전 컬렉터 호환). */
        public static String errStackOf(egovframework.unstructured.collector.common.model.StepType step, String reason) {
            String base = errStackOf(reason);
            if (base == null || step == null) {
                return base;
            }
            int end = base.indexOf("] ");
            return base.substring(0, end + 2) + "[" + step.name() + "] " + base.substring(end + 2);
        }

        /** 실패 사유를 컬렉터 표준 {@code [코드] 상세} 로 만든다. */
        public static String errStackOf(String reason) {
            if (reason == null || reason.isBlank()) {
                return null;
            }
            java.util.regex.Matcher tagged = TAGGED_REASON.matcher(reason.strip());
            if (tagged.matches()) {
                return "[" + tagged.group(2) + "] " + tagged.group(1) + tagged.group(3);
            }
            String r = reason.toLowerCase();
            String code = r.contains("타임아웃") || r.contains("timeout") || r.contains("timed out") ? "TIMEOUT"
                    : r.contains("connect") || r.contains("i/o error") || r.contains("연결") ? "CONNECTION"
                    : "DATA";
            return "[" + code + "] " + reason.strip();
        }
    }

    /** 주요사항 통째 교체 — 로그 컬렉터 {@code ContactRiskDto.ReplaceReq} 와 필드명이 같아야 한다. */
    public record ContactRiskReplaceReq(
            String corrNo,                       // 교정번호
            String contactSeCd,                  // VISIT 접견 · CALL 전화
            LocalDateTime contactDtm,            // 접견 · 통화 일시(KST · offset 없음)
            String execId,                       // 스풀에 넣은 배치(T1) — 추적용
            String regUserId,                    // 비우면 UNSTRUCTURED_COLLECTOR
            List<ContactRiskSignalReq> signals   // 비면 그 녹음의 행을 모두 지운다(분석했지만 주요사항 없음)
    ) {}

    /** WF9 결과 항목 하나 — 로그 컬렉터 {@code ContactRiskDto.SignalReq}. */
    public record ContactRiskSignalReq(
            String signalSeCd,    // FINDING · REVIEW
            Integer signalSn,     // 비우면 같은 구분 안에서 목록 순서로 1부터
            String riskClassCd,   // 위험 분류(WF9 값 그대로 · 50자 넘으면 로그 컬렉터가 자른다)
            String signalCn,      // 화면 '내용' — 되돌린 글(D6)
            JsonNode signalData   // WF9 원본 항목(가린 그대로)
    ) {

        /** 내용을 싣지 않는다. */
        @Override
        public String toString() {
            return "ContactRiskSignalReq[" + signalSeCd + ", " + riskClassCd + ", " + (signalCn == null ? 0 : signalCn.length()) + "자]";
        }
    }
}
