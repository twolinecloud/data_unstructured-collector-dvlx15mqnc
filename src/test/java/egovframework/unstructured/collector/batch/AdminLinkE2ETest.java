package egovframework.unstructured.collector.batch;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import egovframework.unstructured.collector.voice.batch.IdempotencyGuard;
import egovframework.unstructured.collector.voice.source.TestDataSeeder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * admin 연동 — 실제 컨텍스트에서 {@code /internal/**} 를 부른다(배선 · 비동기 실행 · 안전 스위치).
 * admin-api 주소는 비워 조회하지 않는다(dev 프로파일로 돌아도 외부로 나가지 않게 테스트 속성으로 못 박는다).
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("local")
class AdminLinkE2ETest {

    @TempDir
    static Path tmp;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registry.add("voice.source.mode", () -> "DIRECT_JDBC");
        registry.add("voice.source.direct-db.url", () -> egovframework.unstructured.collector.common.config.BoramiTestDb.URL);
        registry.add("voice.source.direct-db.username", () -> egovframework.unstructured.collector.common.config.BoramiTestDb.USER);
        registry.add("log-collector.enabled", () -> "false");
        registry.add("unstructured.admin.base-url", () -> "");
        registry.add("voice.batch.schedule-enabled", () -> "false");
        registry.add("voice.dirs.base-dir", () -> tmp.toString());
        registry.add("voice.dirs.receive-meet", () -> tmp.resolve("raw/meet").toString());
        registry.add("voice.dirs.receive-phone", () -> tmp.resolve("raw/phone").toString());
        registry.add("voice.dirs.work", () -> tmp.resolve("work").toString());
        registry.add("test.seed-original-dir", () -> tmp.resolve("seed_original").toString());
        registry.add("voice.sync.wait-timeout-sec", () -> "15");
        registry.add("voice.sync.stable-check-ms", () -> "50");
        // 바로 실행이 음성 뒤에 이미지도 돈다(개발계 기본과 같게). Admin DB 는 H2 로 못 박는다 — Jenkins 는 dev 프로파일로 테스트한다
        registry.add("unstructured.batch.include-image", () -> "true");
        registry.add("image.admin-db.url", () -> "jdbc:h2:mem:admin-adminlink;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE");
        registry.add("image.admin-db.username", () -> "sa");
        registry.add("image.admin-db.password", () -> "");
    }

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper om;
    @Autowired
    private TestDataSeeder seeder;
    @Autowired
    private IdempotencyGuard idempotency;
    @Autowired
    private UnstructuredJobRunner runner;

    @BeforeEach
    void seed() {
        await().atMost(60, TimeUnit.SECONDS).until(() -> !runner.isRunning());
        idempotency.clearAll();   // 시딩보다 먼저 — 시딩 직후 보라미 동기화 흉내는 처리 표식이 남은 접견을 넣지 않는다
        seeder.seed();
    }

    @Test
    @DisplayName("바로 실행 — 202 즉시 응답(로컬 execId) → 백그라운드에서 음성 배치 완료 · 상태로 확인")
    void runNowAsync() throws Exception {
        String to = LocalDateTime.now().withNano(0).toString();
        String res = mvc.perform(post("/internal/batch/run").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"dataTypeCd\":\"UNSTRUCTURED\",\"targetToDtm\":\"" + to + "\"}"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("RUNNING"))
                .andReturn().getResponse().getContentAsString();
        JsonNode body = om.readTree(res);
        assertThat(body.path("execIdSource").asText()).as("로그 컬렉터 미연동 — 로컬 임시 execId").isEqualTo("LOCAL");
        assertThat(body.path("includeImage").asBoolean()).as("바로 실행은 음성 뒤에 이미지도 돈다(include-image)").isTrue();
        String execId = body.path("execId").asText();

        await().atMost(60, TimeUnit.SECONDS).until(() -> !runner.isRunning());
        JsonNode st = om.readTree(mvc.perform(get("/internal/batch/status").param("execId", execId))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(st.path("job").path("status").asText()).as("결과: %s", st).isEqualTo("DONE");
        assertThat(st.path("job").path("result").asText()).contains("음성 execId=" + execId).contains("성공")
                .contains("이미지 execId=");
        assertThat(st.path("schedule").path("adminEnabled").asBoolean()).isFalse();
    }

    @Test
    @DisplayName("refresh 본문 — VOICE_SCHEDULE_ENABLED=false 면 값만 받고 트리거는 걸지 않는다 · 음성 상태 API 에도 보인다")
    void refreshWithSafetyOff() throws Exception {
        mvc.perform(post("/internal/schedule/refresh").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"dataTypeCd\":\"UNSTRUCTURED\",\"activeYn\":\"Y\",\"execSchedTypeCd\":\"INTERVAL_BASED\",\"schedVal\":\"00:30:00\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result").value("applied:UNSTRUCTURED"));
        mvc.perform(get("/api/v1/voice/status")).andExpect(status().isOk())
                .andExpect(jsonPath("$.batch.schedule.schedVal").value("00:30:00"))
                .andExpect(jsonPath("$.batch.schedule.armed").value(false))
                .andExpect(jsonPath("$.batch.schedule.appliedFrom").value("REFRESH"));
    }

    @Test
    @DisplayName("긴급 재처리 — 로그 컬렉터 미연동이면 원배치를 찾을 수 없어 400 · 화면에는 안내만(미연동 사유 · 실행 ID 는 서버 로그에)")
    void reprocessWithoutCollector() throws Exception {
        mvc.perform(post("/internal/batch/reprocess").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"execId\":\"20260915UNS003\",\"dataTypeCd\":\"UNSTRUCTURED\",\"stepTypeCd\":\"ANALYZE\",\"stepSeq\":2}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(UnstructuredBatchService.MSG_ORIGIN_NOT_FOUND));
    }
}
