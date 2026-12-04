package egovframework.unstructured.collector.common.inbound;

import egovframework.unstructured.collector.common.config.VoiceProperties;
import egovframework.unstructured.collector.common.config.VoiceProperties.InboundNaming;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.mock.env.MockEnvironment;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 파일 확보 설정 — 동기화 폴더 방식 하나뿐이다(2026-12-04 XVARM 브로커 · 되돌리기 제거). 고를 수 없는 이름 규칙에서 기동이 멈추는지,
 * 지운 · 이름이 바뀐 환경 변수가 남아 있으면 기동 로그가 알리는지(값은 적지 않음), 운영 설정 파일에 브로커 · 조인 키가 남지 않았는지 본다
 * (설정 파일은 시험 설정 classpath:/config/ 가 겹치지 않게 스프링 컨텍스트가 아니라 파일을 직접 읽는다).
 */
class InboundConfigTest {

    @Test
    @DisplayName("이름 규칙 — MANIFEST(형식 미정)만 기동을 막는다")
    void blockedNaming() {
        for (InboundNaming n : List.of(InboundNaming.DOC_ID, InboundNaming.SAVE_NAME, InboundNaming.ORIGINAL)) {
            assertThatCode(() -> InboundConfig.check(n)).as(n.name()).doesNotThrowAnyException();
        }
        assertThatThrownBy(() -> InboundConfig.check(InboundNaming.MANIFEST))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("MANIFEST").hasMessageContaining("Q-a");
    }

    @Test
    @DisplayName("확보기 — 동기화 폴더 확보기가 이름 규칙을 달고 선다")
    void syncedAcquirer() {
        VoiceProperties p = new Binder(new MapConfigurationPropertySource(Map.of("voice.inbound.naming", "SAVE_NAME")))
                .bindOrCreate("voice", VoiceProperties.class);
        egovframework.unstructured.collector.common.config.VoiceDirState dirs =
                org.mockito.Mockito.mock(egovframework.unstructured.collector.common.config.VoiceDirState.class);

        SyncedFolderAcquirer a = InboundConfig.synced(p, dirs, java.time.Clock.system(InboundConfig.KST));

        assertThat(a.mode()).isEqualTo("SYNCED(SAVE_NAME)");
    }

    @Test
    @DisplayName("설정이 비면 — 기동 막힘 없음 · 사진 폴더 비움(ROOT 파생) · 동기화 규칙은 기본값 · 공통파일은 MOCK_DEV")
    void defaults() {
        VoiceProperties p = new Binder(new MapConfigurationPropertySource(Map.of()))
                .bindOrCreate("voice", VoiceProperties.class);

        assertThatCode(() -> InboundConfig.check(p.inbound().naming())).doesNotThrowAnyException();
        assertThat(p.dirs().receivePhoto()).isEmpty();
        assertThat(p.dirs().simOriginal()).isEmpty();
        assertThat(p.inbound()).isEqualTo(VoiceProperties.Inbound.defaults());
        assertThat(p.inbound().ignorePatterns()).containsExactly("*.tmp", "*.part", ".*");
        assertThat(p.inbound().reconcile().budgetMin()).isEqualTo(30);
        assertThat(p.inbound().deleteAfter()).isEqualTo(VoiceProperties.DeleteAfter.SUCCESS);
        assertThat(p.source().commonFileMode()).isEqualTo(VoiceProperties.CommonFileMode.MOCK_DEV);
        assertThat(p.source().commonFileMock().schema()).isEqualTo("sm");
    }

    @Test
    @DisplayName("값이 그대로 묶인다(쉼표 목록 · 열거형 · 바뀐 이름) — 지운 키(확보 방식 · 브로커 · 조인)가 남아 있어도 묶기는 깨지지 않는다")
    void bindsOverrides() {
        VoiceProperties p = new Binder(new MapConfigurationPropertySource(Map.ofEntries(
                Map.entry("voice.acquire.mode", "BROKER"),
                Map.entry("voice.broker.mode", "REST"),
                Map.entry("voice.source.xvarm-join", "TRACE"),
                Map.entry("voice.source.common-file-mode", "REAL"),
                Map.entry("voice.source.common-file-mock.schema", "sm2"),
                Map.entry("voice.dirs.sim-original", "/tmp/sim"),
                Map.entry("voice.dirs.receive-photo", "/k8s/unstructured_collector/esb/photo"),
                Map.entry("voice.inbound.naming", "ORIGINAL"),
                Map.entry("voice.inbound.ignore-patterns", "*.tmp,*.part,.*"),
                Map.entry("voice.inbound.reconcile.budget-min", "45"),
                Map.entry("voice.inbound.reconcile.done-marker", "_DONE"),
                Map.entry("voice.inbound.delete-after", "NEVER"))))
                .bindOrCreate("voice", VoiceProperties.class);

        assertThat(p.source().commonFileMode()).isEqualTo(VoiceProperties.CommonFileMode.REAL);
        assertThat(p.source().commonFileMock().schema()).isEqualTo("sm2");
        assertThat(p.dirs().simOriginal()).isEqualTo("/tmp/sim");
        assertThat(p.dirs().receivePhoto()).isEqualTo("/k8s/unstructured_collector/esb/photo");
        assertThat(p.inbound().naming()).isEqualTo(VoiceProperties.InboundNaming.ORIGINAL);
        assertThat(p.inbound().ignorePatterns()).isEqualTo(List.of("*.tmp", "*.part", ".*"));
        assertThat(p.inbound().reconcile().budgetMin()).isEqualTo(45);
        assertThat(p.inbound().reconcile().intervalSec()).as("안 준 값은 기본").isEqualTo(300);
        assertThat(p.inbound().reconcile().doneMarker()).isEqualTo("_DONE");
        assertThat(p.inbound().deleteAfter()).isEqualTo(VoiceProperties.DeleteAfter.NEVER);
    }

    @Test
    @DisplayName("지운 · 이름이 바뀐 환경 변수 — 남은 것만 '이름(사유)' 로 알린다 · 값은 적지 않는다 · 없으면 빈 목록")
    void retiredEnvIsReported() {
        MockEnvironment env = new MockEnvironment()
                .withProperty("VOICE_ACQUIRE_MODE", "BROKER")
                .withProperty("VOICE_XVARM_MODE", "MOCK_DEV")
                .withProperty("VOICE_BROKER_BASE_URL", "http://broker.example:8080");

        List<String> left = InboundConfig.retiredLeft(env);

        assertThat(left).containsExactly(
                "VOICE_ACQUIRE_MODE(동기화 폴더만 쓴다)",
                "VOICE_BROKER_BASE_URL(XVARM 브로커 없음)",
                "VOICE_XVARM_MODE(이름이 바뀌었다 → VOICE_COMMON_FILE_MODE)");
        assertThat(String.join(" ", left)).as("값(주소 등)은 적지 않는다").doesNotContain("broker.example");
        assertThat(InboundConfig.retiredLeft(new MockEnvironment())).isEmpty();
    }

    @Test
    @DisplayName("운영 설정 파일 — 확보 방식 · 브로커 · XVARM 키가 없다 · 공통파일 · 시뮬레이션 원본은 새 이름 · 개발계 · 로컬 대조는 짧게")
    void packagedConfigFiles() throws java.io.IOException {
        Map<String, String> base = yaml("application.yml");
        assertThat(base.get("voice.inbound.reconcile.budget-min")).isEqualTo("${VOICE_INBOUND_RECONCILE_BUDGET_MIN:30}");
        assertThat(base.get("voice.source.common-file-mode")).isEqualTo("${VOICE_COMMON_FILE_MODE:MOCK_DEV}");
        assertThat(base.get("voice.dirs.sim-original")).isEqualTo("${VOICE_SIM_ORIGINAL_DIR:}");
        assertThat(yaml("application-prod.yml").get("voice.source.common-file-mode")).isEqualTo("${VOICE_COMMON_FILE_MODE:REAL}");

        for (String f : List.of("application.yml", "application-local.yml", "application-dev.yml", "application-prod.yml",
                "application-realdb.yml")) {
            assertThat(yaml(f).keySet()).as(f).noneMatch(k -> k.startsWith("voice.acquire.") || k.startsWith("voice.broker.")
                    || k.contains("xvarm"));
        }
        assertThat(yaml("application-dev.yml"))
                .containsEntry("voice.inbound.reconcile.interval-sec", "${VOICE_INBOUND_RECONCILE_INTERVAL_SEC:60}")
                .containsEntry("voice.inbound.reconcile.budget-min", "${VOICE_INBOUND_RECONCILE_BUDGET_MIN:5}");
        assertThat(yaml("application-local.yml"))
                .containsEntry("voice.inbound.reconcile.interval-sec", "${VOICE_INBOUND_RECONCILE_INTERVAL_SEC:10}")
                .containsEntry("voice.inbound.reconcile.budget-min", "${VOICE_INBOUND_RECONCILE_BUDGET_MIN:1}");
    }

    /** 운영 설정 파일(src/main/resources)을 평평한 키로 읽는다 — 값은 자리표시자 그대로. */
    private static Map<String, String> yaml(String name) throws java.io.IOException {
        Map<String, String> out = new java.util.LinkedHashMap<>();
        for (org.springframework.core.env.PropertySource<?> ps : new org.springframework.boot.env.YamlPropertySourceLoader()
                .load(name, new org.springframework.core.io.ClassPathResource(name))) {
            if (ps.getSource() instanceof Map<?, ?> src) {
                src.forEach((k, v) -> out.put(String.valueOf(k), String.valueOf(v)));
            }
        }
        return out;
    }
}
