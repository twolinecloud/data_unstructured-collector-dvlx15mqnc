package egovframework.unstructured.collector;

import egovframework.unstructured.collector.batch.UserFacingRejection;
import egovframework.unstructured.collector.common.config.MockApiBlockFilter;
import egovframework.unstructured.collector.common.config.SourceTestFilter;
import egovframework.unstructured.collector.common.config.TestRunGuard;
import egovframework.unstructured.collector.common.model.BatchWindow;
import egovframework.unstructured.collector.common.sync.MockPhoneFileProvider;
import egovframework.unstructured.collector.common.transfer.AgentConnectorProperties;
import egovframework.unstructured.collector.image.batch.ImageCollectService;
import egovframework.unstructured.collector.voice.batch.VoiceCollectService;
import egovframework.unstructured.collector.voice.risk.RiskWf9Properties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.ActiveProfiles;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// 임시 점검용 — prod 프로파일로 빈 구성이 끝까지 뜨는지만 본다(DB 는 H2 로 대체)
@SpringBootTest(properties = {
        "DB_URL=jdbc:h2:mem:prodboot;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "DB_USER=sa",
        "DB_PASSWORD=",
        "LOG_COLLECTOR_BASE_URL=http://localhost:1/logc",
        "voice.dirs.base-dir=${java.io.tmpdir}/prodboot-root",
        "image.admin-db.url=jdbc:h2:mem:prodboot-admin;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "image.admin-db.username=sa",
        "image.admin-db.password=",
        "spring.task.scheduling.enabled=false"
})
@ActiveProfiles("prod")
class ProdContextBootTest {

    @Autowired
    ApplicationContext ctx;

    @Autowired
    TestRunGuard guard;

    @Autowired
    VoiceCollectService voice;

    @Autowired
    ImageCollectService image;

    @Autowired
    AgentConnectorProperties agentConnector;

    @Autowired
    MockPhoneFileProvider mockPhone;

    @Autowired
    SourceTestFilter sourceTestFilter;

    @Autowired
    RiskWf9Properties wf9;

    @Test
    void prodContextLoads() {
        assertThat(ctx.getEnvironment().getActiveProfiles()).containsExactly("prod");
    }

    // 운영 시험 배치 차단(12-02) — 시험 실행 · 시험용 옵션 · 더미 전화 · 선별 조건 · MOCK 전송이 운영 판에서 막히는지
    @Test
    void prodBlocksTestRuns() {
        assertThat(ctx.getBeansOfType(MockApiBlockFilter.class)).hasSize(1);
        assertThat(guard.blocked()).isTrue();
        assertThatThrownBy(() -> voice.run(BatchWindow.daily(LocalDateTime.of(2026, 12, 2, 0, 0)), null, "TEST", true))
                .isInstanceOf(UserFacingRejection.class).hasMessage(TestRunGuard.MSG);
        assertThatThrownBy(() -> image.run(new ImageCollectService.ImageRunRequest(null, null, 1, null, null, null, "API", false, false, null)))
                .isInstanceOf(UserFacingRejection.class).hasMessage(TestRunGuard.MSG);
        assertThatThrownBy(() -> mockPhone.request(null)).isInstanceOf(IllegalStateException.class);
        assertThat(sourceTestFilter.active()).isFalse();
        assertThat(agentConnector.mode()).isEqualTo(AgentConnectorProperties.Mode.REST);
        assertThat(agentConnector.baseUrl()).isEqualTo("http://agent-connector-dp8qbi7xqh:8080");
    }

    // 운영 WF9 기본 = REST(실호출) — MOCK 의 가이드 예시 빈 결과로 떨어지지 않게
    @Test
    void prodWf9DefaultsToRest() {
        assertThat(wf9.portalMode()).isEqualTo(RiskWf9Properties.PortalMode.REST);
    }
}
