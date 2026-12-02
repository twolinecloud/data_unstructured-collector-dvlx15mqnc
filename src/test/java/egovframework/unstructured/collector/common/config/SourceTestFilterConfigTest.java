package egovframework.unstructured.collector.common.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** 운영 프로필에서는 운영 선별 테스트 조건(SOURCE_TEST_*)을 쓰지 않는다. */
class SourceTestFilterConfigTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 2, 10, 0);

    @Test
    @DisplayName("운영 — SOURCE_TEST_* 가 있어도 조건 없음(기존 조회 기준) · 개발은 그대로 적용")
    void prodIgnoresSourceTestEnv() {
        Map<String, String> env = Map.of(SourceTestFilter.FROM, "2026-11-01", SourceTestFilter.TO, "2026-11-02",
                SourceTestFilter.MAX_ROWS, "5");
        SourceTestFilter prod = SourceTestFilterConfig.build(env, NOW, true);
        assertThat(prod.active()).isFalse();
        assertThat(prod.invalid()).isFalse();
        assertThat(prod.hasPeriod()).isFalse();
        assertThat(SourceTestFilterConfig.build(env, NOW, false).active()).isTrue();
    }

    @Test
    @DisplayName("운영 — 값이 틀려도 배치를 막지 않는다(무시) · 개발은 오류로 본다")
    void prodIgnoresInvalidValues() {
        Map<String, String> env = Map.of(SourceTestFilter.FROM, "not-a-date");
        assertThat(SourceTestFilterConfig.build(env, NOW, true).invalid()).isFalse();
        assertThat(SourceTestFilterConfig.build(env, NOW, false).invalid()).isTrue();
    }
}
