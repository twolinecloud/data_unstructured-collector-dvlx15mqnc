package egovframework.unstructured.collector.voice.risk;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.util.List;
import java.util.regex.Pattern;

/** 접견·전화 위험 신호(제논 WF9) — 1116 통합설계 과제 3. */
@ConfigurationProperties(prefix = "voice.risk-wf9")
public record RiskWf9Properties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("") String spoolDir,
        @DefaultValue("true") boolean skipTestRuns,
        @DefaultValue("300") int maxPending,
        @DefaultValue("4096") long maxSpoolMb,
        @DefaultValue("1800") int analyzeMaxSec,
        @DefaultValue("3") int maxRetries,
        @DefaultValue("300") int retryBaseSec,
        @DefaultValue("48") int maxAgeHours,
        @DefaultValue("0") int dailyLimit,
        @DefaultValue("30") int pollSec,
        @DefaultValue("60") int initialDelaySec,
        @DefaultValue("/api/v1/deid/speech-results") String deidPath,
        @DefaultValue("660") int deidTimeoutSec,
        @DefaultValue("MOCK") PortalMode portalMode,
        @DefaultValue("https://genos.genon.ai/api/gateway/code_serving") String servingBaseUrl,
        @DefaultValue("709") String servingId,
        @DefaultValue("10721") String servingRev,
        @DefaultValue("") String authKey,
        @DefaultValue("2026-12-11") String authKeyExpiresOn,
        @DefaultValue("pt6i_10rw_jsd9") String portalEndpoint,
        @DefaultValue("10") int portalConnectTimeoutSec,
        @DefaultValue("300") int portalTimeoutSec,
        // 목록 기본값은 배열로 쓴다 — 쉼표 문자열 하나("a,b")로 쓰면 쪼개지지 않고 원소 하나짜리 목록이 된다(2026-11-20 바로잡음 · 운영은 application.yml 이 같은 값을 문자열로 넘겨 쪼개졌기 때문에 드러나지 않았다)
        @DefaultValue({"content", "주요사항", "내용", "description", "summary", "text", "detail", "reason", "evidence", "finding",
                "review", "message"})
        List<String> contentFields,
        @DefaultValue({"risk_type", "riskClassCode", "risk_class_code", "riskClassCd", "risk_class_cd", "위험분류", "위험유형", "riskType",
                "riskClass", "risk_class", "category", "code"})
        List<String> riskClassFields,
        @DefaultValue("true") boolean afterSend,
        @DefaultValue("168") int sendWaitMaxHours
) {

    /** MOCK — 네트워크 없이 가이드의 최종 응답 예시({@code {"findings":[],"reviews":[]}})를 돌려준다 · REST — 실제로 부른다. */
    public enum PortalMode {
        MOCK,  // 네트워크 없이 가이드 예시 빈 결과
        REST   // Code Serving 실호출
    }

    /** 서빙 ID · 리비전 — 숫자만(경로에 그대로 붙으므로 {@code /} · {@code ..} 따위가 끼지 않게). */
    private static final Pattern DIGITS = Pattern.compile("[0-9]{1,12}");

    public RiskWf9Properties {
        spoolDir = spoolDir == null ? "" : spoolDir.strip();
        portalMode = portalMode == null ? PortalMode.MOCK : portalMode;
        servingBaseUrl = servingBaseUrl == null ? "" : servingBaseUrl.strip().replaceAll("/+$", "");
        servingId = servingId == null ? "" : servingId.strip();
        servingRev = servingRev == null ? "" : servingRev.strip();
        authKey = authKey == null ? "" : authKey.strip();
        authKeyExpiresOn = authKeyExpiresOn == null ? "" : authKeyExpiresOn.strip();
        portalEndpoint = portalEndpoint == null ? "" : portalEndpoint.strip();
        contentFields = clean(contentFields);
        riskClassFields = clean(riskClassFields);
    }

    /** AuthKey 가 채워졌는가 — 값은 돌려주지 않는다. */
    public boolean hasAuthKey() {
        return !authKey.isEmpty();
    }

    /** AuthKey 만료까지 남은 날(만료일 당일 0 · 지났으면 음수). */
    public Long authKeyDaysLeft(java.time.LocalDate today) {
        if (authKeyExpiresOn.isEmpty()) {
            return null;
        }
        try {
            return java.time.temporal.ChronoUnit.DAYS.between(today, java.time.LocalDate.parse(authKeyExpiresOn));
        } catch (java.time.format.DateTimeParseException e) {
            return null;
        }
    }

    /** 서빙 ID · 리비전이 숫자인가. */
    public boolean servingPathValid() {
        return DIGITS.matcher(servingId).matches() && DIGITS.matcher(servingRev).matches();
    }

    /** 부를 주소 — {@code {servingBaseUrl}/{servingId}/{servingRev}/run}. 키가 들어가지 않으므로 로그에 남겨도 된다. */
    public String servingRunUrl() {
        return servingBaseUrl + "/" + servingId + "/" + servingRev + "/run";
    }

    /** AuthKey 를 싣지 않는다(설정을 통째로 찍는 로그에 새지 않게). */
    @Override
    public String toString() {
        return "RiskWf9Properties[enabled=" + enabled + ", spoolDir=" + spoolDir + ", portalMode=" + portalMode
                + ", serving=" + servingRunUrl() + ", portalEndpoint=" + portalEndpoint + ", afterSend=" + afterSend
                + ", authKey=" + (hasAuthKey() ? "있음" : "없음") + "]";
    }

    private static List<String> clean(List<String> in) {
        return in == null ? List.of() : in.stream().filter(s -> s != null && !s.isBlank()).map(String::strip).toList();
    }
}
