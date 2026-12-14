package egovframework.unstructured.collector.common.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** 운영 안전장치 — 개발 · 로컬이 아니면 시험 화면 · 장애 주입 API 에 닿지 못한다. */
class TestApiBlockFilterTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(TestApiBlockFilter.class);

    @ParameterizedTest
    @ValueSource(strings = {"prod", "staging", "test"})
    @DisplayName("개발 · 로컬이 아니면 필터가 켜진다 — 새 환경도 닫힌 쪽으로 간다")
    void activeOutsideDevAndLocal(String profile) {
        runner.withPropertyValues("spring.profiles.active=" + profile)
                .run(ctx -> assertThat(ctx).hasSingleBean(TestApiBlockFilter.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"dev", "local"})
    @DisplayName("개발 · 로컬은 필터가 없다 — 시험 화면이 그대로 동작한다")
    void inactiveOnDevAndLocal(String profile) {
        runner.withPropertyValues("spring.profiles.active=" + profile)
                .run(ctx -> assertThat(ctx).doesNotHaveBean(TestApiBlockFilter.class));
    }

    @Test
    @DisplayName("막는 범위 — 정확히 그 경로와 그 아래만")
    void blockedPaths() {
        assertThat(TestApiBlockFilter.isBlocked("/api/v1/test")).isTrue();
        assertThat(TestApiBlockFilter.isBlocked("/api/v1/test/modes/commonFile")).isTrue();

        assertThat(TestApiBlockFilter.isBlocked("/api/v1/testimony")).isFalse();
        assertThat(TestApiBlockFilter.isBlocked("/api/v1/voice/status")).isFalse();
        assertThat(TestApiBlockFilter.isBlocked("/internal/unstructured/run")).isFalse();
        assertThat(TestApiBlockFilter.isBlocked(null)).isFalse();
    }

    @Test
    @DisplayName("운영 시험 실행 차단 — 음성 직접 실행 · 멱등 초기화 · 시험 화면 화면 · 샘플은 막고, 정기 배치 · admin 연동 · 사진 수동 실행은 둔다")
    void blocksTestRunsButKeepsOperations() {
        for (String p : new String[]{"/api/v1/voice/batches/daily", "/api/v1/voice/batches/periodic", "/api/v1/voice/batches/manual",
                "/api/v1/voice/batches/resume", "/api/v1/voice/batches/on-demand", "/api/v1/voice/idempotency"}) {
            assertThat(TestApiBlockFilter.isBlocked(p)).as(p).isTrue();
        }
        for (String p : new String[]{"/api/v1/voice/batches/dailyX", "/api/v1/voice/batches/preserved", "/api/v1/voice/batches/progress",
                "/api/v1/voice/batches/cancel", "/api/v1/voice/batches/pending", "/api/v1/voice/batches/watermark",
                "/api/v1/image/batches", "/api/v1/image/progress", "/api/v1/image/cancel",
                "/internal/batch/run", "/internal/batch/reprocess", "/internal/batch/cloud-send", "/internal/batch/status",
                "/internal/schedule/refresh", "/internal/collect/unstructured-incremental", "/internal/collect/reprocess",
                "/actuator/health"}) {
            assertThat(TestApiBlockFilter.isBlocked(p)).as(p).isFalse();
        }
    }

    /** 실제 Tomcat 으로 — 인코딩 · 세미콜론 · 경로 정규화는 MockMvc 로는 재현되지 않는다. */
    @Nested
    @SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
    @ActiveProfiles("local")
    class OnRealServer {

        @TempDir
        static Path tmp;

        @DynamicPropertySource
        static void props(DynamicPropertyRegistry registry) {
            registry.add("voice.source.mode", () -> "DIRECT_JDBC");
        registry.add("voice.source.direct-db.url", () -> egovframework.unstructured.collector.common.config.BoramiTestDb.URL);
        registry.add("voice.source.direct-db.username", () -> egovframework.unstructured.collector.common.config.BoramiTestDb.USER);
            registry.add("voice.dirs.base-dir", () -> tmp.toString());
            registry.add("voice.dirs.receive-meet", () -> tmp.resolve("raw/meet").toString());
            registry.add("voice.dirs.receive-phone", () -> tmp.resolve("raw/phone").toString());
            registry.add("voice.dirs.work", () -> tmp.resolve("work").toString());
            registry.add("test.seed-original-dir", () -> tmp.resolve("seed_original").toString());
            registry.add("log-collector.enabled", () -> "false");
            registry.add("voice.batch.schedule-enabled", () -> "false");
        }

        /** local 프로필에서는 필터가 꺼지므로 시험에서만 켠다. */
        @TestConfiguration
        static class FilterOn {
            @Bean
            TestApiBlockFilter testApiBlockFilter() {
                return new TestApiBlockFilter();
            }
        }

        @LocalServerPort
        int port;

        private final HttpClient http = HttpClient.newHttpClient();

        private HttpResponse<String> send(String method, String rawPath) throws Exception {
            HttpRequest req = HttpRequest.newBuilder(URI.create("http://localhost:" + port + rawPath))
                    .method(method, HttpRequest.BodyPublishers.noBody()).build();
            return http.send(req, HttpResponse.BodyHandlers.ofString());
        }

        @Test
        @DisplayName("장애 주입 · 모드 변경 호출이 404 와 안내 문구를 받는다")
        void blocksWithMessage() throws Exception {
            for (String[] c : new String[][]{
                    {"PUT", "/api/v1/test/modes/commonFile?value=REAL"},
                    {"GET", "/api/v1/test/modes"},
                    {"POST", "/api/v1/voice/batches/daily?test=true"},
                    {"POST", "/api/v1/voice/batches/manual?test=true"},
                    {"POST", "/api/v1/voice/batches/on-demand"},
                    {"DELETE", "/api/v1/voice/idempotency"}}) {
                HttpResponse<String> r = send(c[0], c[1]);
                assertThat(r.statusCode()).as(c[0] + " " + c[1]).isEqualTo(404);
                assertThat(r.body()).as(c[1]).contains("운영 환경에서는 제공하지 않는 API 입니다");
            }
        }

        @Test
        @DisplayName("막지 않는 API 는 그대로 동작한다 — 필터가 전체를 막는 것이 아니다")
        void otherApisStillWork() throws Exception {
            assertThat(send("GET", "/api/v1/image/status").statusCode()).isEqualTo(200);
            assertThat(send("GET", "/api/v1/image/progress").statusCode()).isEqualTo(200);
        }
    }
}
