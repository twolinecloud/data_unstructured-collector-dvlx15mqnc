package egovframework.unstructured.collector.common.config;

import egovframework.unstructured.collector.batch.UserFacingRejection;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 운영 보호 — 개발 · 로컬이 아니면(모르는 프로필 포함) 시험 실행을 거절한다. */
class TestRunGuardTest {

    private static TestRunGuard guardFor(String... active) {
        MockEnvironment env = new MockEnvironment();
        env.setDefaultProfiles("local");   // application.yml spring.profiles.default 와 같게
        env.setActiveProfiles(active);
        return new TestRunGuard(env);
    }

    @ParameterizedTest
    @ValueSource(strings = {"prod", "staging", "test"})
    @DisplayName("개발 · 로컬이 아니면 막는다 — 새 환경도 닫힌 쪽")
    void blocksOutsideDevAndLocal(String profile) {
        assertThat(guardFor(profile).blocked()).isTrue();
    }

    @Test
    @DisplayName("개발 · 로컬 · 프로필 없음(기본 local)은 막지 않는다")
    void allowsDevLocalAndDefault() {
        assertThat(guardFor("dev").blocked()).isFalse();
        assertThat(guardFor("local").blocked()).isFalse();
        assertThat(guardFor().blocked()).isFalse();
    }

    @Test
    @DisplayName("운영에서 시험 실행이면 400 안내(60자 이내 · 영문 없음) · 시험이 아니면 통과 · 개발은 시험도 통과")
    void rejectsOnlyTestRunsInProd() {
        TestRunGuard prod = TestRunGuard.blockAll();
        assertThatThrownBy(() -> prod.requireNotTest(true, "음성 배치 · triggerBy=API"))
                .isInstanceOf(UserFacingRejection.class).hasMessage(TestRunGuard.MSG)
                .satisfies(e -> assertThat(((UserFacingRejection) e).detail()).contains("음성 배치 · triggerBy=API"));
        assertThatCode(() -> prod.requireNotTest(false, "정기 배치")).doesNotThrowAnyException();
        assertThatCode(() -> TestRunGuard.allowAll().requireNotTest(true, "시험")).doesNotThrowAnyException();
        assertThat(TestRunGuard.MSG.length()).isLessThanOrEqualTo(UserFacingRejection.MAX_MESSAGE_LEN);
        assertThat(TestRunGuard.MSG).doesNotContainPattern("[A-Za-z]");
    }
}
