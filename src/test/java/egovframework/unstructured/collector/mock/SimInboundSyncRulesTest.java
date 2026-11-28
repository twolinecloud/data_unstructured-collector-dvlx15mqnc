package egovframework.unstructured.collector.mock;

import egovframework.unstructured.collector.common.config.VoiceProperties.InboundNaming;
import egovframework.unstructured.collector.common.inbound.InboundKey;
import egovframework.unstructured.collector.common.inbound.InboundKind;
import egovframework.unstructured.collector.common.inbound.SourceFileAcquirer;
import egovframework.unstructured.collector.voice.source.BoramiSourceClient;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 보라미 동기화 흉내의 규칙 — 장애 고르는 순서 · 놓을 이름 · 바꿔 끼워 쓰기 · 브로커 방식 · 자동 끔(XVARM 제거 2-7).
 */
class SimInboundSyncRulesTest {

    @TempDir
    Path tmp;

    @Test
    @DisplayName("장애는 앞에서부터 차례로 — 없음 → 크기 0 → 쓰는 중 → 같은 이름 둘 → 정상 · 음수는 0 · 바로잡기는 1시간까지")
    void faultOrderAndNormalize() {
        SimInboundSync.Faults f = SimInboundSync.Faults.normalize(new SimInboundSync.Faults(1, 2, 1, 1, 99_999));
        assertThat(f.pick(0)).isEqualTo(SimInboundSync.Fault.MISSING);
        assertThat(f.pick(1)).isEqualTo(SimInboundSync.Fault.ZERO_BYTE);
        assertThat(f.pick(2)).isEqualTo(SimInboundSync.Fault.ZERO_BYTE);
        assertThat(f.pick(3)).isEqualTo(SimInboundSync.Fault.TEMP_NAME);
        assertThat(f.pick(4)).isEqualTo(SimInboundSync.Fault.AMBIGUOUS);
        assertThat(f.pick(5)).isEqualTo(SimInboundSync.Fault.NONE);
        assertThat(f.fixAfterSec()).isEqualTo(SimInboundSync.MAX_FIX_SEC);
        assertThat(f.any()).isTrue();

        SimInboundSync.Faults n = SimInboundSync.Faults.normalize(new SimInboundSync.Faults(-3, null, 0, null, -1));
        assertThat(n.any()).isFalse();
        assertThat(n.pick(0)).isEqualTo(SimInboundSync.Fault.NONE);
        assertThat(SimInboundSync.Faults.normalize(null)).isEqualTo(SimInboundSync.Faults.none());
    }

    @Test
    @DisplayName("놓을 이름 — DOC_ID.확장자(없으면 기본) · ORIGINAL 은 원본명 · 경로 글자가 섞이면 놓지 않는다")
    void placedName() {
        assertThat(InboundKey.photo("SIMIMGD000012", "SIMIMG00001_2.jpg", "k").placedName(InboundNaming.DOC_ID, "jpg"))
                .isEqualTo("SIMIMGD000012.jpg");
        assertThat(InboundKey.photo("DOC1", "noext", "k").placedName(InboundNaming.DOC_ID, "jpg")).isEqualTo("DOC1.jpg");
        assertThat(InboundKey.photo("DOC1", "a.PNG", "k").placedName(InboundNaming.ORIGINAL, "jpg")).isEqualTo("a.PNG");
        assertThat(InboundKey.photo(null, "a.jpg", "k").placedName(InboundNaming.DOC_ID, "jpg")).as("DOC_ID 없음").isNull();
        assertThat(InboundKey.photo("../x", "a.jpg", "k").placedName(InboundNaming.DOC_ID, "jpg")).isNull();
        assertThat(InboundKey.photo("D", "sub/a.jpg", "k").placedName(InboundNaming.ORIGINAL, "jpg")).isNull();
        assertThat(InboundKey.photo("D", ".hidden", "k").placedName(InboundNaming.ORIGINAL, "jpg")).isNull();
        assertThat(InboundKey.photo("D", "a.jpg", "k").placedName(InboundNaming.MANIFEST, "jpg")).isNull();
    }

    @Test
    @DisplayName("바꿔 끼워 쓰기 — 다 쓴 뒤 한 번에 나타나고 임시 파일은 남지 않는다 · 같은 이름이면 덮어쓴다")
    void writeAtomic() throws IOException {
        Path f = tmp.resolve("20261128/DOC1.wav");
        SimInboundSync.writeAtomic(f, new byte[]{1, 2, 3});
        SimInboundSync.writeAtomic(f, new byte[]{9});
        assertThat(Files.readAllBytes(f)).containsExactly(9);
        try (Stream<Path> s = Files.list(f.getParent())) {
            assertThat(s.map(p -> p.getFileName().toString()).toList()).containsExactly("DOC1.wav");
        }
    }

    @Test
    @DisplayName("브로커 방식 — 흉내 낼 것이 없다(조회 · 쓰기 없음) · 생성 알림도 그냥 지나간다")
    void brokerModeDoesNothing() {
        SourceFileAcquirer acquirer = mock(SourceFileAcquirer.class);
        when(acquirer.mode()).thenReturn("BROKER(MOCK)");
        when(acquirer.reconcilesBatch()).thenReturn(false);
        BoramiSourceClient source = mock(BoramiSourceClient.class);
        SimInboundSync sync = new SimInboundSync(null, null, acquirer, source, null, null, null, null, null, true);

        Map<String, Object> out = sync.sync(SimInboundSync.Request.all(), "MANUAL");
        sync.onSeeded(new SimSeededEvent("SIM_SEED", Set.of(InboundKind.MEET), null, null, DummyTarget.SIMULATOR));

        assertThat(out.get("used")).isEqualTo(false);
        assertThat((String) out.get("note")).contains("브로커 방식");
        verifyNoInteractions(source);
    }

    @Test
    @DisplayName("자동 끔 — 동기화 방식이어도 생성 알림에는 아무것도 하지 않는다")
    void autoOffIgnoresSeeded() {
        SourceFileAcquirer acquirer = mock(SourceFileAcquirer.class);
        when(acquirer.reconcilesBatch()).thenReturn(true);
        BoramiSourceClient source = mock(BoramiSourceClient.class);
        SimInboundSync sync = new SimInboundSync(null, null, acquirer, source, null, null, null, null, null, false);

        sync.onSeeded(new SimSeededEvent("DUMMY", Set.of(InboundKind.MEET, InboundKind.PHOTO), null, null, null));

        verifyNoInteractions(source, acquirer);
    }

    @Test
    @DisplayName("한 줄 요약 — 종류별 건수 · 넣지 않은 이유 · 치움 · 장애 이름은 한글 · 바로잡기 · 폴더 못 읽음")
    void line() {
        Map<String, Object> meet = new java.util.LinkedHashMap<>();
        meet.put("targets", 4);
        meet.put("placed", 2);
        meet.put("overwritten", 2);
        meet.put("tidied", 1);
        meet.put("faultsMade", Map.of("MISSING", 1));
        meet.put("fixScheduled", 1);
        meet.put("fixAfterSec", 30);
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("meet", meet);
        out.put("photo", Map.of("error", "동기화 폴더를 읽을 수 없다 — x"));

        assertThat(SimInboundSync.line(out)).isEqualTo(
                "접견 대상 4 · 넣음 2 · 덮어씀 2 · 치움 1 · 장애 없음 1 · 30초 뒤 바로잡기 1 / 사진 동기화 폴더를 읽을 수 없다 — x");
        // 왜 안 넣었나 — 이미 처리 · DOC_ID 없음 · 상한 넘음만 붙인다(다른 용도 행은 세지 않는다)
        Map<String, Object> done = new java.util.LinkedHashMap<>();
        done.put("targets", 0);
        done.put("skipped", Map.of("processed", 7, "otherOwner", 3, "overLimit", 2));
        assertThat(SimInboundSync.line(Map.of("meet", done))).isEqualTo("접견 대상 0 · 넣음 0 · 덮어씀 0 · 이미 처리 7 · 상한 넘음 2");
        assertThat(SimInboundSync.line(Map.of())).isEqualTo("넣을 종류 없음");
    }

    @Test
    @DisplayName("생성 알림 — 보낼 곳이 없거나 종류가 비면 보내지 않는다 · 종류는 고쳐 담는다")
    void eventPublish() {
        SimSeededEvent.publish(null, new SimSeededEvent("X", Set.of(InboundKind.MEET), null, null, null));
        org.springframework.context.ApplicationEventPublisher events = mock(org.springframework.context.ApplicationEventPublisher.class);
        SimSeededEvent.publish(events, new SimSeededEvent("X", null, null, null, null));
        verifyNoInteractions(events);
        assertThat(new SimSeededEvent("X", Set.of(InboundKind.PHOTO), null, null, null).kinds()).containsExactly(InboundKind.PHOTO);
    }
}
