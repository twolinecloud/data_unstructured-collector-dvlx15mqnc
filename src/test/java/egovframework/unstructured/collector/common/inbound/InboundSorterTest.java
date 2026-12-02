package egovframework.unstructured.collector.common.inbound;

import egovframework.unstructured.collector.common.config.VoiceProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** ESB 후처리(2026-12-02 결정 ④) — 도착이 확인된 파일만 정리 폴더로 옮기고, 못 옮기면 수신 폴더에서 그대로 읽는다. */
class InboundSorterTest {

    @TempDir
    Path tmp;

    /** 오늘 = 2026-11-29(KST) 03:30. */
    private final FakeTime clock = new FakeTime(LocalDateTime.of(2026, 11, 29, 3, 30));
    private Path rcv;
    private Path sorted;

    @BeforeEach
    void setUp() throws IOException {
        rcv = Files.createDirectories(tmp.resolve("esb/meet"));
        sorted = tmp.resolve("meet");
    }

    private VoiceProperties props(Map<String, String> extra) {
        Map<String, String> m = new HashMap<>();
        m.put("voice.sync.stable-check-ms", "50");
        m.putAll(extra);
        return ListingInboundLocatorTest.props(m);
    }

    /** 대조 한 번(기다리지 않음) 뒤 후처리. */
    private Reconciled reconcileAndSort(Map<String, String> extra, InboundKey... keys) {
        VoiceProperties p = props(extra);
        ListingInboundLocator l = new ListingInboundLocator(k -> rcv, k -> sorted, p, clock);
        Reconciled r = new PollingArrivalReconciler(l, p, clock, clock)
                .reconcile(InboundKind.MEET, List.of(), List.of(keys), WaitBudget.lookOnce(clock), () -> false);
        return new InboundSorter(l, p, clock).sort(r);
    }

    private Reconciled reconcileAndSort(InboundKey... keys) {
        return reconcileAndSort(Map.of(), keys);
    }

    private static InboundKey key(String docId) {
        return new InboundKey(InboundKind.MEET, docId, docId + ".wav", "wav", "K-" + docId);
    }

    private static Path put(Path dir, String rel, String body) throws IOException {
        Path p = dir.resolve(rel);
        Files.createDirectories(p.getParent());
        Files.writeString(p, body, StandardCharsets.UTF_8);
        return p;
    }

    private static Path pathOf(Reconciled r, InboundKey k) {
        return r.arrival(k).orElseThrow().path();
    }

    @Test
    @DisplayName("옮긴다 — 수신 날짜 폴더 이름 그대로 · 이름 그대로 · 내용 그대로 · 수신 폴더에서는 사라진다")
    void movesKeepingInboundDate() throws IOException {
        Path src = put(rcv, "20261128/DOC1.wav", "abc");

        Reconciled r = reconcileAndSort(key("DOC1"));

        Path dst = sorted.resolve("20261128/DOC1.wav");
        assertThat(pathOf(r, key("DOC1"))).isEqualTo(dst);
        assertThat(r.arrival(key("DOC1")).orElseThrow().size()).isEqualTo(3);
        assertThat(Files.readString(dst)).isEqualTo("abc");
        assertThat(src).doesNotExist();
    }

    @Test
    @DisplayName("수신 폴더 루트에 온 파일은 오늘(KST) 날짜 폴더로 · 날짜 폴더를 안 쓰면 정리 폴더 루트로")
    void rootFileGoesToTodayOrRoot() throws IOException {
        put(rcv, "DOC1.wav", "a");
        assertThat(pathOf(reconcileAndSort(key("DOC1")), key("DOC1"))).isEqualTo(sorted.resolve("20261129/DOC1.wav"));

        put(rcv, "DOC2.wav", "b");
        Reconciled flat = reconcileAndSort(Map.of("voice.inbound.date-subdir", "false"), key("DOC2"));
        assertThat(pathOf(flat, key("DOC2"))).isEqualTo(sorted.resolve("DOC2.wav"));
    }

    @Test
    @DisplayName("이미 정리 폴더에 있던 건(재처리)은 그대로 둔다")
    void alreadySortedIsLeft() throws IOException {
        Path p = put(sorted, "20261127/DOC1.wav", "a");

        Reconciled r = reconcileAndSort(key("DOC1"));

        assertThat(pathOf(r, key("DOC1"))).isEqualTo(p);
        assertThat(p).exists();
    }

    @Test
    @DisplayName("sort=false · delete-after=NEVER 면 옮기지 않는다 — 정리 폴더도 만들지 않는다")
    void disabledLeavesInbound() throws IOException {
        Path src = put(rcv, "20261129/DOC1.wav", "a");

        assertThat(pathOf(reconcileAndSort(Map.of("voice.inbound.sort", "false"), key("DOC1")), key("DOC1"))).isEqualTo(src);
        assertThat(pathOf(reconcileAndSort(Map.of("voice.inbound.delete-after", "NEVER"), key("DOC1")), key("DOC1"))).isEqualTo(src);
        assertThat(src).exists();
        assertThat(sorted).doesNotExist();
        assertThat(InboundSorter.enabled(props(Map.of()).inbound())).isTrue();
        assertThat(InboundSorter.enabled(props(Map.of("voice.inbound.sort", "false")).inbound())).isFalse();
    }

    @Test
    @DisplayName("대조 뒤 크기가 바뀌었거나 사라졌으면 옮기지 않는다 — 확보가 그 사유로 실패시킨다")
    void sizeChangedOrVanishedIsLeft() throws IOException {
        Path src = put(rcv, "20261129/DOC1.wav", "abc");
        Path gone = rcv.resolve("20261129/DOC2.wav");
        VoiceProperties p = props(Map.of());
        ListingInboundLocator l = new ListingInboundLocator(k -> rcv, k -> sorted, p, clock);
        Reconciled before = new Reconciled(true, InboundKind.MEET,
                Map.of(key("DOC1"), new Reconciled.Arrival(src, 2, "wav", List.of()),
                        key("DOC2"), new Reconciled.Arrival(gone, 5, "wav", List.of())),
                Map.of(), 0, 0, 0, 1, Duration.ZERO, false, false, null, null);

        Reconciled r = new InboundSorter(l, p, clock).sort(before);

        assertThat(pathOf(r, key("DOC1"))).isEqualTo(src);
        assertThat(pathOf(r, key("DOC2"))).isEqualTo(gone);
        assertThat(src).exists();
        assertThat(sorted.resolve("20261129/DOC1.wav")).doesNotExist();
    }

    @Test
    @DisplayName("정리 폴더에 같은 이름의 지난 사본이 있으면 새로 온 것으로 덮어쓴다 — 사본 목록에서도 뺀다")
    void overwritesSameNameInSortedFolder() throws IOException {
        put(sorted, "20261128/DOC1.wav", "old");
        put(rcv, "20261128/DOC1.wav", "new!");

        Reconciled r = reconcileAndSort(key("DOC1"));

        Path dst = sorted.resolve("20261128/DOC1.wav");
        assertThat(pathOf(r, key("DOC1"))).isEqualTo(dst);
        assertThat(Files.readString(dst)).isEqualTo("new!");
        assertThat(r.arrival(key("DOC1")).orElseThrow().copies()).isEmpty();
    }

    @Test
    @DisplayName("옮길 폴더에 이름 규칙상 같은 다른 파일(확장자만 다름)이 있으면 옮기지 않는다 — 같이 두면 다음 대조가 모호")
    void sameStemOtherNameIsLeft() throws IOException {
        Path twin = put(sorted, "20261128/DOC1.mp3", "old");
        Path src = put(rcv, "20261128/DOC1.wav", "new");

        Reconciled r = reconcileAndSort(key("DOC1"));

        assertThat(pathOf(r, key("DOC1"))).isEqualTo(src);
        assertThat(twin).exists();
        Reconciled again = reconcileAndSort(key("DOC1"));
        assertThat(again.failure(key("DOC1"))).as("다음 대조도 모호가 아니다").isEmpty();
    }

    @Test
    @DisplayName("옮기지 못하면(정리 폴더 자리에 파일이 있음) 수신 폴더에서 그대로 읽는다 — 배치는 멈추지 않는다")
    void moveFailureIsLeft() throws IOException {
        Files.createDirectories(sorted);
        Files.writeString(sorted.resolve("20261129"), "not a dir");
        Path src = put(rcv, "20261129/DOC1.wav", "a");

        Reconciled r = reconcileAndSort(key("DOC1"));

        assertThat(pathOf(r, key("DOC1"))).isEqualTo(src);
        assertThat(src).exists();
    }

    @Test
    @DisplayName("같은 파일(DOC_ID)을 쓰는 건이 여럿이면 한 번만 옮기고 모두 새 경로를 받는다")
    void sharedFileMovedOnce() throws IOException {
        put(rcv, "20261129/DOCP.jpg", "jpg");
        InboundKey a = new InboundKey(InboundKind.MEET, "DOCP", "a.jpg", "jpg", "C1#1");
        InboundKey b = new InboundKey(InboundKind.MEET, "DOCP", "b.jpg", "jpg", "C2#1");

        Reconciled r = reconcileAndSort(a, b);

        Path dst = sorted.resolve("20261129/DOCP.jpg");
        assertThat(pathOf(r, a)).isEqualTo(dst);
        assertThat(pathOf(r, b)).isEqualTo(dst);
        assertThat(Files.readString(dst)).isEqualTo("jpg");
    }

    @Test
    @DisplayName("대조 안 함 · 실패만 · 폴더를 못 읽은 결과는 그대로 돌려준다")
    void passesThroughWhenNothingToMove() throws IOException {
        VoiceProperties p = props(Map.of());
        InboundSorter s = new InboundSorter(new ListingInboundLocator(k -> rcv, k -> sorted, p, clock), p, clock);
        Reconciled notUsed = Reconciled.notUsed();

        assertThat(s.sort(notUsed)).isSameAs(notUsed);
        assertThat(s.sort(null)).isNull();
        Reconciled missing = reconcileAndSort(key("DOC9"));
        assertThat(missing.failure(key("DOC9"))).isPresent();
        assertThat(sorted).doesNotExist();
        assertThat(s.disabledReason(InboundKind.MEET)).isNull();
        assertThat(new InboundSorter(new ListingInboundLocator(k -> rcv, k -> rcv, p, clock), p, clock)
                .disabledReason(InboundKind.MEET)).contains("수신 폴더와 같음");
    }
}
