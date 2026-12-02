package egovframework.unstructured.collector.common.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// 저장 경로 ROOT_DIR 자동값 — 개발계 /k8s · 운영(prod) /kcais · Windows 로컬
class DeployEnvPresetRootTest {

    @Test
    @DisplayName("prod 프로파일(Linux)은 /kcais/unstructured_collector")
    void prodUsesKcais() {
        assertThat(DeployEnvPreset.defaultRoot(false, List.of("prod"))).isEqualTo("/kcais/unstructured_collector");
    }

    @Test
    @DisplayName("dev 프로파일(Linux)은 그대로 /k8s/unstructured_collector")
    void devKeepsK8s() {
        assertThat(DeployEnvPreset.defaultRoot(false, List.of("dev"))).isEqualTo("/k8s/unstructured_collector");
        assertThat(DeployEnvPreset.defaultRoot(false, List.of("default"))).isEqualTo("/k8s/unstructured_collector");
    }

    @Test
    @DisplayName("Windows 는 프로파일과 무관하게 C:/k8s/unstructured_collector")
    void windowsKeepsLocal() {
        assertThat(DeployEnvPreset.defaultRoot(true, List.of("prod"))).isEqualTo("C:/k8s/unstructured_collector");
        assertThat(DeployEnvPreset.defaultRoot(true, List.of("local"))).isEqualTo("C:/k8s/unstructured_collector");
    }

    @Test
    @DisplayName("볼륨 점검 — ROOT 가 /kcais 아래면 자동 · 설정(개발계 VOICE_BASE_DIR) 모두 본다 · Windows · /k8s · 임시 경로는 안 본다")
    void mountCheckFollowsRoot() {
        assertThat(DeployEnvPreset.needsMountCheck(false, "/kcais/unstructured_collector")).isTrue();
        assertThat(DeployEnvPreset.needsMountCheck(false, "/kcais")).isTrue();
        assertThat(DeployEnvPreset.needsMountCheck(false, "/kcaisX/unstructured_collector")).isFalse();
        assertThat(DeployEnvPreset.needsMountCheck(false, "/k8s/unstructured_collector")).isFalse();
        assertThat(DeployEnvPreset.needsMountCheck(false, "/tmp/prodboot-root")).isFalse();
        assertThat(DeployEnvPreset.needsMountCheck(true, "/kcais/unstructured_collector")).isFalse();
    }

    @Test
    @DisplayName("운영 볼륨이 있으면 통과 · 없으면 기동을 멈춘다")
    void requireMounted(@TempDir Path tmp) {
        assertThatCode(() -> DeployEnvPreset.requireMounted(tmp)).doesNotThrowAnyException();
        assertThatThrownBy(() -> DeployEnvPreset.requireMounted(tmp.resolve("kcais")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("dataMountPath");
    }
}
