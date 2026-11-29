package egovframework.unstructured.collector.mock;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** 음성 STT · 비식별 검증 파이프라인 설정 — {@code unstructured.mock.stt-deid.*}(시뮬레이터 11번 탭 · 일 단위 자동 생성). */
@ConfigurationProperties(prefix = "unstructured.mock.stt-deid")
public record SttDeidProperties(
        @DefaultValue("VOICE_STT_DEID") String jobId,       // T1 작업 ID(컬렉터 JobId 열거형 밖 — 이름을 함께 보낸다)
        @DefaultValue("음성 STT·비식별 검증") String jobNm,        // T1 작업명
        @DefaultValue("/api/v1/deid/run") String deidPath,  // 커넥터 비식별 경로
        @DefaultValue("660") int deidReadTimeoutSec,        // 커넥터 응답 상한(초)
        @DefaultValue("") String airMode,                   // 커넥터 {@code airMode}(REAL · MOCK)
        @DefaultValue("true") boolean seedPii,              // 가상 개인정보 문장을 덧붙일지 — 화면은 실행마다 고른다(일 단위는 이 값)
        @DefaultValue("20") int keepRuns,                   // 최근 실행 보관 수(메모리 · 적재 폴더)
        @DefaultValue Daily daily                           // 일 단위 자동 생성에 붙이는 음성 건
) {

    /** 일 단위 음성 건 — 건수 · 길이를 이 범위에서 무작위로 고른다. */
    public record Daily(
            @DefaultValue("true") boolean enabled,  // 일 단위 자동 생성(스케줄 · 즉시 실행)에 붙일지
            @DefaultValue("3") int minItems,        // 최소 건수
            @DefaultValue("5") int maxItems,        // 최대 건수
            @DefaultValue("20") int minSec,         // 최소 길이(초)
            @DefaultValue("300") int maxSec         // 최대 길이(초) — 제논 한 번 호출 한도(600초) 안
    ) {}
}
