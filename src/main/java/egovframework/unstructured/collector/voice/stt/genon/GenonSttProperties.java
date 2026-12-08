package egovframework.unstructured.collector.voice.stt.genon;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** 제논(GenOS) 음성 STT — 외부망 호출 가이드(2026-12-08판) 기준 설정. */
@ConfigurationProperties(prefix = "genon.stt")
public record GenonSttProperties(
        @DefaultValue("MOCK") Mode mode,
        @DefaultValue("https://genos.genon.ai/api/gateway/code_serving/1007/11516") String baseUrl,
        @DefaultValue("") String apiKey,
        @DefaultValue("") String keyExpiresOn,
        @DefaultValue("300") int timeoutSec,
        @DefaultValue("10") int connectTimeoutSec,
        @DefaultValue("268435456") long maxBytes,
        @DefaultValue("3900") int maxDurationSec,
        @DefaultValue("1") int maxConcurrency,
        @DefaultValue("360") int queueTimeoutSec,
        @DefaultValue("3") int busyRetries,
        @DefaultValue("5000") long busyRetryMaxWaitMs,
        @DefaultValue("1800") int chunkMaxSec,
        @DefaultValue("15") int chunkSearchSec,
        @DefaultValue("true") boolean requireKey   // REST 에 키가 꼭 있어야 하나 — 키 없이 받는 온프레미스 호출점이면 false
) {

    /** MOCK — 네트워크 없이 제논과 같은 모양을 돌려준다 · REST — 실제로 부른다. */
    public enum Mode {
        MOCK,  // 내부 Mock STT
        REST   // 제논 REST 실호출
    }
}
