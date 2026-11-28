package egovframework.unstructured.collector.common.inbound;

import egovframework.unstructured.collector.common.config.VoiceProperties;
import egovframework.unstructured.collector.common.config.VoiceProperties.AcquireMode;
import egovframework.unstructured.collector.common.config.VoiceProperties.InboundNaming;
import egovframework.unstructured.collector.common.config.VoiceProperties.XvarmJoin;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 파일 확보 방식 설정(2026-11-28 XVARM 제거 1 · 2단계) — 기본값이 <b>동기화 방식</b>(SYNCED · XVARM 조인 NONE · 2-8 전환)인지
 * (코드 기본값 · 운영 설정 파일 둘 다 — 시험 설정 classpath:/config/application.yml 이 기존 시험을 브로커 방식으로 묶어 두므로
 * 설정 파일은 스프링 컨텍스트가 아니라 파일을 직접 읽는다), 고를 수 없는 조합에서 기동이 멈추는지,
 * SYNCED 를 고르면 동기화 폴더 확보기가 서는지 본다.
 */
class InboundConfigTest {

    @Test
    @DisplayName("막는 조합 — BROKER 에 XVARM 조인 없음 · SYNCED 에 MANIFEST(형식 미정). SYNCED 는 조인과 무관하게 돈다")
    void blockedCombinations() {
        assertThatCode(() -> InboundConfig.check(AcquireMode.BROKER, XvarmJoin.TRACE, InboundNaming.DOC_ID)).doesNotThrowAnyException();
        assertThatCode(() -> InboundConfig.check(AcquireMode.SYNCED, XvarmJoin.NONE, InboundNaming.DOC_ID)).doesNotThrowAnyException();
        assertThatCode(() -> InboundConfig.check(AcquireMode.SYNCED, XvarmJoin.TRACE, InboundNaming.ORIGINAL)).doesNotThrowAnyException();
        assertThatCode(() -> InboundConfig.check(AcquireMode.BROKER, XvarmJoin.TRACE, InboundNaming.MANIFEST))
                .as("브로커 방식은 동기화 이름 규칙을 쓰지 않는다").doesNotThrowAnyException();
        assertThatThrownBy(() -> InboundConfig.check(AcquireMode.BROKER, XvarmJoin.NONE, InboundNaming.DOC_ID))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("xvarm-join=TRACE");
        assertThatThrownBy(() -> InboundConfig.check(AcquireMode.SYNCED, XvarmJoin.NONE, InboundNaming.MANIFEST))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("MANIFEST").hasMessageContaining("Q-a");
    }

    @Test
    @DisplayName("SYNCED 빈 — 동기화 폴더 확보기 · FILEKEY 불필요 · 배치 앞 대조 · 원본은 우리 것이 아님")
    void syncedAcquirerFlags() {
        VoiceProperties p = new Binder(new MapConfigurationPropertySource(Map.of("voice.acquire.mode", "SYNCED")))
                .bindOrCreate("voice", VoiceProperties.class);
        egovframework.unstructured.collector.common.config.VoiceDirState dirs =
                org.mockito.Mockito.mock(egovframework.unstructured.collector.common.config.VoiceDirState.class);

        SyncedFolderAcquirer a = InboundConfig.synced(p, dirs, java.time.Clock.system(InboundConfig.KST));

        assertThat(a.mode()).isEqualTo("SYNCED(DOC_ID)");
        assertThat(a.requiresFileKey()).isFalse();
        assertThat(a.reconcilesBatch()).isTrue();
        assertThat(a.ownsReceivedFile()).isFalse();
    }

    @Test
    @DisplayName("설정이 비면 동기화 방식(2-8) — SYNCED · NONE(기동 막힘 없음) · 사진 폴더 비움(ROOT 파생) · 동기화 규칙은 기본값")
    void defaultsAreSynced() {
        VoiceProperties p = new Binder(new MapConfigurationPropertySource(Map.of()))
                .bindOrCreate("voice", VoiceProperties.class);

        assertThat(p.acquire().mode()).isEqualTo(AcquireMode.SYNCED);
        assertThat(p.source().xvarmJoin()).isEqualTo(XvarmJoin.NONE);
        assertThatCode(() -> InboundConfig.check(p.acquire().mode(), p.source().xvarmJoin(), p.inbound().naming()))
                .doesNotThrowAnyException();
        assertThat(p.dirs().receivePhoto()).isEmpty();
        assertThat(p.inbound()).isEqualTo(VoiceProperties.Inbound.defaults());
        assertThat(p.inbound().ignorePatterns()).containsExactly("*.tmp", "*.part", ".*");
        assertThat(p.inbound().reconcile().budgetMin()).isEqualTo(30);
        assertThat(p.inbound().deleteAfter()).isEqualTo(VoiceProperties.DeleteAfter.SUCCESS);
    }

    @Test
    @DisplayName("환경 변수 값(쉼표 목록 · 열거형 · 되돌리기 BROKER · TRACE)이 그대로 묶인다 — 제외 목록은 원소 3개")
    void bindsOverrides() {
        VoiceProperties p = new Binder(new MapConfigurationPropertySource(Map.of(
                "voice.acquire.mode", "BROKER",
                "voice.source.xvarm-join", "TRACE",
                "voice.dirs.receive-photo", "/k8s/unstructured_collector/esb/photo",
                "voice.inbound.naming", "ORIGINAL",
                "voice.inbound.ignore-patterns", "*.tmp,*.part,.*",
                "voice.inbound.reconcile.budget-min", "45",
                "voice.inbound.reconcile.done-marker", "_DONE",
                "voice.inbound.delete-after", "NEVER")))
                .bindOrCreate("voice", VoiceProperties.class);

        assertThat(p.acquire().mode()).isEqualTo(AcquireMode.BROKER);
        assertThat(p.source().xvarmJoin()).isEqualTo(XvarmJoin.TRACE);
        assertThat(p.dirs().receivePhoto()).isEqualTo("/k8s/unstructured_collector/esb/photo");
        assertThat(p.inbound().naming()).isEqualTo(VoiceProperties.InboundNaming.ORIGINAL);
        assertThat(p.inbound().ignorePatterns()).isEqualTo(List.of("*.tmp", "*.part", ".*"));
        assertThat(p.inbound().reconcile().budgetMin()).isEqualTo(45);
        assertThat(p.inbound().reconcile().intervalSec()).as("안 준 값은 기본").isEqualTo(300);
        assertThat(p.inbound().reconcile().doneMarker()).isEqualTo("_DONE");
        assertThat(p.inbound().deleteAfter()).isEqualTo(VoiceProperties.DeleteAfter.NEVER);
    }

    @Test
    @DisplayName("운영 설정 파일 — 기본 SYNCED · NONE(환경 변수로만 되돌림) · 프로필은 확보 방식을 정하지 않음 · 운영은 되돌리기용 브로커 REST 유지 · 개발계 · 로컬 대조는 짧게")
    void packagedConfigFiles() throws java.io.IOException {
        Map<String, String> base = yaml("application.yml");
        assertThat(base.get("voice.acquire.mode")).isEqualTo("${VOICE_ACQUIRE_MODE:SYNCED}");
        assertThat(base.get("voice.source.xvarm-join")).isEqualTo("${VOICE_XVARM_JOIN:NONE}");
        assertThat(base.get("voice.inbound.reconcile.budget-min")).isEqualTo("${VOICE_INBOUND_RECONCILE_BUDGET_MIN:30}");

        for (String f : List.of("application-local.yml", "application-dev.yml", "application-prod.yml")) {
            assertThat(yaml(f)).as(f).doesNotContainKeys("voice.acquire.mode", "voice.source.xvarm-join");
        }
        assertThat(yaml("application-prod.yml").get("voice.broker.mode")).isEqualTo("${VOICE_BROKER_MODE:REST}");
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
