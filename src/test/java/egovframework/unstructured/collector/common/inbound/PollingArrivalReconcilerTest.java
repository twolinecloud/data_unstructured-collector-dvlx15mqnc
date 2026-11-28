package egovframework.unstructured.collector.common.inbound;

import egovframework.unstructured.collector.common.config.VoiceProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 도착 대조기(2-2) — 계획서 3.3 단위 체크: 다 있음 · 늦게 옴 · 예산 초과 · 빈 폴더 · 끝 표식 · 중단 · 예산 공유 ·
 * 한 번만 볼 무리 · 쓰기 안 끝남 · 폴더를 못 읽음. 가짜 시계라 30분 대기를 실제로 기다리지 않는다.
 */
class PollingArrivalReconcilerTest {

    @TempDir
    Path tmp;

    /** 오늘 = 2026-11-29(KST) 03:30 — 일배치 시각. */
    private final FakeTime clock = new FakeTime(LocalDateTime.of(2026, 11, 29, 3, 30));
    private Path meet;

    @BeforeEach
    void setUp() throws IOException {
        meet = Files.createDirectories(tmp.resolve("meet"));
    }

    private PollingArrivalReconciler reconciler(Map<String, String> extra) {
        Map<String, String> m = new HashMap<>();
        m.put("voice.sync.stable-check-ms", "50");
        m.putAll(extra);
        VoiceProperties props = ListingInboundLocatorTest.props(m);
        Path photo = tmp.resolve("photo");
        Path meetRoot = meet;
        InboundLocator locator = new ListingInboundLocator(k -> k == InboundKind.MEET ? meetRoot : photo, props, clock);
        return new PollingArrivalReconciler(locator, props, clock, clock);
    }

    private PollingArrivalReconciler reconciler() {
        return reconciler(Map.of());
    }

    /** 30분 · 300초 — 일배치 기본. */
    private WaitBudget daily() {
        return WaitBudget.of(clock, Duration.ofMinutes(30), Duration.ofSeconds(300), Integer.MAX_VALUE);
    }

    private Path put(String rel, String body) {
        try {
            Path p = meet.resolve(rel);
            Files.createDirectories(p.getParent());
            Files.writeString(p, body, StandardCharsets.UTF_8);
            return p;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static InboundKey key(String docId) {
        return new InboundKey(InboundKind.MEET, docId, docId + ".wav", "wav", "K-" + docId);
    }

    @Test
    @DisplayName("다 있으면 한 번 보고 끝 — 쓰기 끝 판정은 한꺼번에 한 번(건마다 기다리지 않는다)")
    void allPresentFirstRound() {
        List<InboundKey> keys = new ArrayList<>();
        for (int i = 1; i <= 20; i++) {
            put("20261129/DOC" + i + ".wav", "audio-" + i);
            keys.add(key("DOC" + i));
        }

        Reconciled r = reconciler().reconcile(InboundKind.MEET, keys, List.of(), daily(), () -> false);

        assertThat(r.used()).isTrue();
        assertThat(r.arrived()).hasSize(20);
        assertThat(r.failed()).isEmpty();
        assertThat(r.rounds()).isEqualTo(1);
        assertThat(clock.sleptMs()).as("20건이어도 쓰기 끝 판정은 50ms 한 번").isEqualTo(50);
        assertThat(r.arrival(key("DOC7")).orElseThrow().path().getFileName().toString()).isEqualTo("DOC7.wav");
        assertThat(r.summary()).startsWith("기대 20 · 도착 20 · 미도착 0");
    }

    @Test
    @DisplayName("늦게 온 건은 다음 회차에 받는다 — 300초 뒤 다시 본다")
    void lateArrivalNextRound() {
        put("20261129/DOC1.wav", "a");
        clock.at(Duration.ofMinutes(3), () -> put("20261129/DOC2.wav", "b"));
        List<String> rounds = new ArrayList<>();

        Reconciled r = reconciler().reconcile(InboundKind.MEET, List.of(key("DOC1"), key("DOC2")), List.of(), daily(),
                () -> false, (round, expected, arrived, next) ->
                        rounds.add(round + "회 " + arrived + "/" + expected + " 다음 " + next.toSeconds() + "초"));

        assertThat(r.arrived()).containsOnlyKeys(key("DOC1"), key("DOC2"));
        assertThat(r.failed()).isEmpty();
        assertThat(r.rounds()).isEqualTo(2);
        assertThat(rounds).containsExactly("1회 1/2 다음 300초", "2회 2/2 다음 0초");
        assertThat(r.waited()).isBetween(Duration.ofSeconds(300), Duration.ofSeconds(301));
    }

    @Test
    @DisplayName("예산을 넘기면 그 건만 실패 — 사유에 찾는 이름과 기다린 시간만")
    void budgetExceededFailsOnlyMissing() {
        put("20261129/DOC1.wav", "a");
        WaitBudget b = WaitBudget.of(clock, Duration.ofMinutes(10), Duration.ofSeconds(300), Integer.MAX_VALUE);

        Reconciled r = reconciler().reconcile(InboundKind.MEET, List.of(key("DOC1"), key("DOC2")), List.of(), b, () -> false);

        assertThat(r.arrived()).containsOnlyKeys(key("DOC1"));
        assertThat(r.failure(key("DOC2"))).hasValue("동기화 폴더에 파일이 없다 — DOC2.* · 10분 대기");
        assertThat(r.rounds()).isEqualTo(3);
        assertThat(r.missing()).isEqualTo(1);
        assertThat(r.waited()).isEqualTo(Duration.ofMinutes(10));
    }

    @Test
    @DisplayName("빈 폴더 — 기다린 끝에 전부 미도착(폴더 오류가 아니다)")
    void emptyFolderAllMissing() {
        Reconciled r = reconciler().reconcile(InboundKind.MEET, List.of(key("DOC1"), key("DOC2")), List.of(),
                WaitBudget.lookOnce(clock), () -> false);

        assertThat(r.unreadable()).isNull();
        assertThat(r.index().total()).isZero();
        assertThat(r.failed()).containsOnlyKeys(key("DOC1"), key("DOC2"));
        assertThat(r.failure(key("DOC1"))).hasValue("동기화 폴더에 파일이 없다 — DOC1.* · 한 번 확인 · 기다리지 않음");
        assertThat(clock.sleptMs()).isZero();
    }

    @Test
    @DisplayName("보라미 끝 표식이 오늘 있으면 더 기다리지 않는다")
    void doneMarkerStopsWaiting() throws IOException {
        Path marker = put("_DONE", "");
        Files.setLastModifiedTime(marker, FileTime.from(clock.instant().minusSeconds(600)));

        Reconciled r = reconciler(Map.of("voice.inbound.reconcile.done-marker", "_DONE"))
                .reconcile(InboundKind.MEET, List.of(key("DOC1")), List.of(), daily(), () -> false);

        assertThat(r.doneMarker()).isTrue();
        assertThat(r.rounds()).isEqualTo(1);
        assertThat(clock.sleptMs()).isZero();
        assertThat(r.failure(key("DOC1"))).hasValueSatisfying(v -> assertThat(v).endsWith("· 보라미 끝 표식 확인"));
        assertThat(r.summary()).contains("끝 표식 확인");
    }

    @Test
    @DisplayName("기다리는 중에 중단하면 곧바로 멈춘다 — 남은 건은 중단 사유")
    void cancelDuringWait() {
        put("20261129/DOC1.wav", "a");
        AtomicBoolean cancel = new AtomicBoolean();
        clock.at(Duration.ofMinutes(2), () -> cancel.set(true));

        Reconciled r = reconciler().reconcile(InboundKind.MEET, List.of(key("DOC1"), key("DOC2")), List.of(), daily(),
                cancel::get);

        assertThat(r.canceled()).isTrue();
        assertThat(r.arrived()).containsOnlyKeys(key("DOC1"));
        assertThat(r.failure(key("DOC2"))).hasValue(PollingArrivalReconciler.CANCELED);
        assertThat(r.waited()).as("300초를 다 자지 않는다").isLessThan(Duration.ofSeconds(121));
    }

    @Test
    @DisplayName("예산은 배치가 같이 쓴다 — 앞 청크가 다 쓰면 뒤 청크는 한 번만 본다")
    void sharedBudgetAcrossChunks() {
        WaitBudget b = WaitBudget.of(clock, Duration.ofMinutes(10), Duration.ofSeconds(300), Integer.MAX_VALUE);
        PollingArrivalReconciler rec = reconciler();

        Reconciled first = rec.reconcile(InboundKind.MEET, List.of(key("DOC1")), List.of(), b, () -> false);
        long afterFirst = clock.sleptMs();
        Reconciled second = rec.reconcile(InboundKind.MEET, List.of(key("DOC2")), List.of(), b, () -> false);

        assertThat(first.failure(key("DOC1"))).hasValue("동기화 폴더에 파일이 없다 — DOC1.* · 10분 대기");
        assertThat(afterFirst).isEqualTo(600_000);
        assertThat(second.rounds()).isEqualTo(1);
        assertThat(clock.sleptMs()).as("뒤 청크는 더 자지 않는다").isEqualTo(afterFirst);
        assertThat(second.failure(key("DOC2"))).hasValue("동기화 폴더에 파일이 없다 — DOC2.* · 한 번 확인 · 기다리지 않음");
    }

    @Test
    @DisplayName("한 번만 볼 무리((나) — 전에 못 받은 사진)는 첫 회차로 끝 — 뒤에 와도 이번엔 받지 않는다")
    void onceKeysNeverWait() {
        put("20261129/OLD1.wav", "x");
        clock.at(Duration.ofMinutes(1), () -> {
            put("20261129/DOC1.wav", "a");
            put("20261129/OLD2.wav", "y");
        });

        Reconciled r = reconciler().reconcile(InboundKind.MEET, List.of(key("DOC1")), List.of(key("OLD1"), key("OLD2")),
                daily(), () -> false);

        assertThat(r.arrived()).containsOnlyKeys(key("DOC1"), key("OLD1"));
        assertThat(r.failure(key("OLD2"))).hasValue("동기화 폴더에 파일이 없다 — OLD2.* · 한 번 확인 · 기다리지 않음");
        assertThat(r.rounds()).isEqualTo(2);
    }

    @Test
    @DisplayName("기다릴 무리와 한 번 볼 무리에 같은 건이 있으면 기다리는 쪽으로 친다")
    void waitWinsOverOnce() {
        clock.at(Duration.ofMinutes(1), () -> put("20261129/DOC1.wav", "a"));

        Reconciled r = reconciler().reconcile(InboundKind.MEET, List.of(key("DOC1")), List.of(key("DOC1")), daily(),
                () -> false);

        assertThat(r.arrived()).containsOnlyKeys(key("DOC1"));
        assertThat(r.expectedCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("크기 0 · 크기가 계속 변하는 파일은 받지 않는다 — '쓰기가 끝나지 않았다'(미도착과 따로 센다)")
    void unstableFilesAreNotTaken() {
        put("20261129/DOC1.wav", "");
        Path growing = put("20261129/DOC2.wav", "abc");
        clock.everySleep(() -> append(growing));

        Reconciled r = reconciler().reconcile(InboundKind.MEET, List.of(key("DOC1"), key("DOC2")), List.of(),
                WaitBudget.lookOnce(clock), () -> false);

        assertThat(r.arrived()).isEmpty();
        assertThat(r.failure(key("DOC1"))).hasValue("쓰기가 끝나지 않았다 — DOC1.wav (크기 0)");
        assertThat(r.failure(key("DOC2"))).hasValue("쓰기가 끝나지 않았다 — DOC2.wav (크기 3 → 4 bytes)");
        assertThat(r.unstable()).isEqualTo(2);
        assertThat(r.missing()).isZero();
    }

    @Test
    @DisplayName("쓰는 중이던 파일은 쓰기가 끝난 뒤 회차에 받는다")
    void growingFileTakenWhenStable() {
        Path growing = put("20261129/DOC1.wav", "abc");
        Instant stopGrowingAt = clock.instant().plus(Duration.ofMinutes(1));
        clock.everySleep(() -> {
            if (clock.instant().isBefore(stopGrowingAt)) {
                append(growing);
            }
        });

        Reconciled r = reconciler().reconcile(InboundKind.MEET, List.of(key("DOC1")), List.of(), daily(), () -> false);

        assertThat(r.arrived()).containsOnlyKeys(key("DOC1"));
        assertThat(r.rounds()).isEqualTo(2);
        assertThat(r.arrival(key("DOC1")).orElseThrow().size()).isGreaterThan(3);
    }

    @Test
    @DisplayName("폴더를 못 읽으면 기다리지 않는다 — 받을 건 전부를 그 사유로 실패")
    void unreadableFolderFailsAllWithoutWaiting() throws IOException {
        Files.delete(meet);

        Reconciled r = reconciler().reconcile(InboundKind.MEET, List.of(key("DOC1")), List.of(key("DOC2")), daily(),
                () -> false);

        assertThat(r.unreadable()).contains("동기화 폴더를 읽을 수 없다").contains("폴더가 없다");
        assertThat(r.failed()).containsOnlyKeys(key("DOC1"), key("DOC2"));
        assertThat(r.failure(key("DOC1"))).hasValue(r.unreadable());
        assertThat(r.index()).isNull();
        assertThat(clock.sleptMs()).isZero();
        assertThat(r.summary()).startsWith("폴더를 읽지 못함 — 받을 2건 실패");
    }

    @Test
    @DisplayName("같은 폴더에 같은 이름이 둘이면 그 건은 기다리지 않고 실패 — 다른 건은 그대로 받는다")
    void ambiguousFailsWithoutWaiting() {
        put("20261129/DOC1.wav", "a");
        put("20261129/DOC1.mp3", "b");
        put("20261129/DOC2.wav", "c");

        Reconciled r = reconciler().reconcile(InboundKind.MEET, List.of(key("DOC1"), key("DOC2")), List.of(), daily(),
                () -> false);

        assertThat(r.arrived()).containsOnlyKeys(key("DOC2"));
        assertThat(r.failure(key("DOC1"))).hasValue("같은 이름의 파일이 둘 이상이다 — DOC1.mp3, DOC1.wav · 보라미 확인");
        assertThat(r.ambiguous()).isEqualTo(1);
        assertThat(r.rounds()).isEqualTo(1);
        assertThat(r.missing()).isZero();
    }

    @Test
    @DisplayName("찾을 이름(DOC_ID)이 없는 건은 바로 실패 — 폴더도 보지 않는다")
    void unsearchableKeyFailsImmediately() {
        InboundKey noDoc = new InboundKey(InboundKind.MEET, null, "a.wav", "wav", "K-1");

        Reconciled r = reconciler().reconcile(InboundKind.MEET, List.of(noDoc), List.of(), daily(), () -> false);

        assertThat(r.failure(noDoc)).hasValue("동기화 폴더에서 찾을 이름이 없다 — 공통파일 DOC_ID 가 비어 있다");
        assertThat(r.rounds()).isZero();
        assertThat(r.index()).isNull();
    }

    @Test
    @DisplayName("다른 날짜 폴더의 같은 이름은 사본으로 함께 넘긴다(성공하면 같이 지운다) · 대상 밖 파일 수를 센다")
    void copiesAndExtras() throws IOException {
        Path older = put("20261128/DOC1.wav", "old");
        Path newer = put("20261129/DOC1.wav", "new!");
        Files.setLastModifiedTime(older, FileTime.from(clock.instant().minusSeconds(86_400)));
        Files.setLastModifiedTime(newer, FileTime.from(clock.instant().minusSeconds(60)));
        put("20261129/OTHER.wav", "z");

        Reconciled r = reconciler().reconcile(InboundKind.MEET, List.of(key("DOC1")), List.of(), daily(), () -> false);

        Reconciled.Arrival a = r.arrival(key("DOC1")).orElseThrow();
        assertThat(a.path()).isEqualTo(newer);
        assertThat(a.size()).isEqualTo(4);
        assertThat(a.copies()).containsExactly(older);
        assertThat(r.extras()).isEqualTo(1);
    }

    private static void append(Path p) {
        try {
            Files.writeString(p, "+", StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
