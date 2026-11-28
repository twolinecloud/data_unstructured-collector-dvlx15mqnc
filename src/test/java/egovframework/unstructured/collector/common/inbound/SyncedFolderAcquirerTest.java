package egovframework.unstructured.collector.common.inbound;

import egovframework.unstructured.collector.common.config.VoiceDirState;
import egovframework.unstructured.collector.common.config.VoiceProperties;
import egovframework.unstructured.collector.common.model.VoiceFile;
import egovframework.unstructured.collector.common.model.VoiceKind;
import egovframework.unstructured.collector.common.model.VoiceTarget;
import egovframework.unstructured.collector.common.util.SilentWav;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 동기화 폴더 확보(2-3) — 계획서 3.3 '확보: 크기 0 · 크기 변함 · 정상 / 동기화 파일을 옮기거나 고치지 않음'.
 * 대조 결과에서 파일을 집고, 대조 뒤 바뀐 파일은 받지 않고, 대조 목록에 없던 건은 그 자리에서 한 번만 본다.
 */
class SyncedFolderAcquirerTest {

    @TempDir
    Path tmp;

    private final FakeTime clock = new FakeTime(LocalDateTime.of(2026, 11, 29, 3, 30));
    private Path meet;
    private Path photo;
    private VoiceDirState dirs;

    @BeforeEach
    void setUp() throws IOException {
        meet = Files.createDirectories(tmp.resolve("esb/meet"));
        photo = Files.createDirectories(tmp.resolve("esb/photo"));
        dirs = mock(VoiceDirState.class);
        when(dirs.baseDir()).thenReturn(tmp.toString());
    }

    private SyncedFolderAcquirer acquirer(Map<String, String> extra) {
        Map<String, String> m = new HashMap<>();
        m.put("voice.sync.stable-check-ms", "50");
        m.putAll(extra);
        VoiceProperties props = ListingInboundLocatorTest.props(m);
        ListingInboundLocator locator = new ListingInboundLocator(k -> k == InboundKind.MEET ? meet : photo, props, clock);
        return new SyncedFolderAcquirer(new PollingArrivalReconciler(locator, props, clock, clock), locator, props, dirs, clock);
    }

    private SyncedFolderAcquirer acquirer() {
        return acquirer(Map.of());
    }

    private static VoiceTarget target(String docId) {
        return new VoiceTarget(VoiceKind.MEET, "CORR1", "TARE-" + docId, docId, null, false, null, "/data001",
                "mock_meet_001.m4a", null, LocalDateTime.now(), docId + ".m4a");
    }

    private Path put(Path dir, String rel, byte[] body) throws IOException {
        Path p = dir.resolve(rel);
        Files.createDirectories(p.getParent());
        Files.write(p, body);
        return p;
    }

    private Reconciled prepareMeet(SyncedFolderAcquirer a, VoiceTarget... targets) {
        List<InboundKey> keys = new ArrayList<>();
        for (VoiceTarget t : targets) {
            keys.add(InboundKey.meet(t));
        }
        return a.prepare(InboundKind.MEET, keys, List.of(), WaitBudget.lookOnce(clock), () -> false, null);
    }

    @Test
    @DisplayName("정상 — 대조 결과의 파일을 그대로 집는다(옮기거나 고치지 않음 · 이름이 DOC_ID 라도 형식은 매직 넘버로)")
    void takesArrivalReadOnly() throws IOException {
        byte[] wav = SilentWav.of(1);
        Path file = put(meet, "20261129/DOC1.wav", wav);
        FileTime before = Files.getLastModifiedTime(file);
        SyncedFolderAcquirer a = acquirer();
        VoiceTarget t = target("DOC1");

        VoiceFile f = a.acquireMeet(t, "EXEC1", prepareMeet(a, t), () -> false);

        assertThat(f.path()).isEqualTo(file);
        assertThat(f.sizeBytes()).isEqualTo(wav.length);
        assertThat(f.format()).isEqualTo("wav");
        assertThat(f.decrypted()).isFalse();
        assertThat(f.target()).isSameAs(t);
        assertThat(file).exists();
        assertThat(Files.readAllBytes(file)).isEqualTo(wav);
        assertThat(Files.getLastModifiedTime(file)).isEqualTo(before);
    }

    @Test
    @DisplayName("대조 실패 사유를 그대로 던진다 — T4 사유가 된다")
    void failureReasonPassesThrough() {
        SyncedFolderAcquirer a = acquirer();
        VoiceTarget t = target("DOC1");
        Reconciled r = prepareMeet(a, t);

        assertThatThrownBy(() -> a.acquireMeet(t, "EXEC1", r, () -> false))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("동기화 폴더에 파일이 없다 — DOC1.* · 한 번 확인 · 기다리지 않음");
    }

    @Test
    @DisplayName("대조 뒤 크기가 바뀌었으면 받지 않는다 — 보라미가 덮어쓰는 중")
    void sizeChangedAfterReconcile() throws IOException {
        Path file = put(meet, "DOC1.wav", SilentWav.of(1));
        SyncedFolderAcquirer a = acquirer();
        VoiceTarget t = target("DOC1");
        Reconciled r = prepareMeet(a, t);
        long before = Files.size(file);
        Files.write(file, SilentWav.of(2));

        assertThatThrownBy(() -> a.acquireMeet(t, "EXEC1", r, () -> false))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("쓰기가 끝나지 않았다 — DOC1.wav (대조 때 " + before + " → 지금 " + Files.size(file) + " bytes)");
    }

    @Test
    @DisplayName("대조 뒤 사라졌으면 그 사유로 실패")
    void vanishedAfterReconcile() throws IOException {
        Path file = put(meet, "DOC1.wav", SilentWav.of(1));
        SyncedFolderAcquirer a = acquirer();
        VoiceTarget t = target("DOC1");
        Reconciled r = prepareMeet(a, t);
        Files.delete(file);

        assertThatThrownBy(() -> a.acquireMeet(t, "EXEC1", r, () -> false))
                .hasMessage("동기화 파일이 대조 뒤 사라졌다 — DOC1.wav");
    }

    @Test
    @DisplayName("대조 목록에 없던 건(대조 안 함 포함)은 그 자리에서 한 번만 본다 — 기다리지 않는다")
    void notExpectedLooksOnce() throws IOException {
        put(meet, "20261128/DOC2.wav", SilentWav.of(1));
        SyncedFolderAcquirer a = acquirer();
        Reconciled onlyDoc1 = prepareMeet(a, target("DOC1"));

        assertThat(a.acquireMeet(target("DOC2"), "EXEC1", onlyDoc1, () -> false).path().getFileName().toString())
                .isEqualTo("DOC2.wav");
        assertThat(a.acquireMeet(target("DOC2"), "EXEC1", Reconciled.notUsed(), () -> false).sizeBytes()).isPositive();
        assertThatThrownBy(() -> a.acquireMeet(target("DOC3"), "EXEC1", null, () -> false))
                .hasMessage("동기화 폴더에 파일이 없다 — DOC3.* · 한 번 확인 · 기다리지 않음");
        assertThat(clock.sleptMs()).as("쓰기 끝 판정(50ms)만 · 대기 없음").isLessThanOrEqualTo(150);
    }

    @Test
    @DisplayName("사진 — 대조 결과의 파일 · 표본 기록 한 줄 · 매핑 filekey 는 base-dir 상대 경로(밖이면 절대 경로)")
    void photoPathTraceAndRecordKey() throws IOException {
        Path file = put(photo, "20261129/DOCP.jpg", new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 1, 2, 3});
        SyncedFolderAcquirer a = acquirer();
        InboundKey key = InboundKey.photo("DOCP", "IMG_0001.JPG", "C1#1");
        Reconciled r = a.prepare(InboundKind.PHOTO, List.of(key), List.of(), WaitBudget.lookOnce(clock), () -> false, null);
        SourceFileAcquirer.PhotoRequest req = new SourceFileAcquirer.PhotoRequest("DOCP", null, "RID1", "img_C1_1.bin", false, key);
        List<String[]> trace = new ArrayList<>();

        Path got = a.acquirePhoto(req, r, () -> false, (title, kind, command, result) -> trace.add(new String[]{title, kind, command, result}));

        assertThat(got).isEqualTo(file);
        assertThat(trace).hasSize(1);
        assertThat(trace.get(0)[1]).isEqualTo("SHELL");
        assertThat(trace.get(0)[2]).contains("docp");
        assertThat(trace.get(0)[3]).startsWith("DOCP.jpg · 6 bytes");
        assertThat(a.photoRecordKey(req, got)).isEqualTo("esb/photo/20261129/DOCP.jpg");
        Path outside = tmp.getParent().resolve("elsewhere/DOCP.jpg");
        assertThat(a.photoRecordKey(req, outside)).isEqualTo(outside.toAbsolutePath().normalize().toString().replace('\\', '/'));
    }

    @Test
    @DisplayName("대기 예산 — 일배치 30분 · 300초 / 주기 한 번 / 재처리 reopen-rounds 회")
    void openBudgetByPolicy() {
        SyncedFolderAcquirer a = acquirer(Map.of("voice.inbound.reconcile.reopen-rounds", "3"));

        WaitBudget daily = a.openBudget(WaitPolicy.WAIT);
        assertThat(daily.waits()).isTrue();
        assertThat(daily.remaining(clock)).isEqualTo(Duration.ofMinutes(30));
        assertThat(daily.interval()).isEqualTo(Duration.ofSeconds(300));
        assertThat(a.openBudget(WaitPolicy.LOOK_ONCE).waits()).isFalse();
        assertThat(a.openBudget(WaitPolicy.REOPEN).maxRounds()).isEqualTo(3);
        assertThat(acquirer().openBudget(WaitPolicy.REOPEN).waits()).as("기본 reopen-rounds=1 — 한 번 보고 끝").isFalse();
    }

    @Test
    @DisplayName("대기 정책 고르기 — 재처리 > 주기 창 > 그 밖(일배치 · 바로 실행)")
    void waitPolicyChoice() {
        assertThat(WaitPolicy.of("DAILY", false)).isEqualTo(WaitPolicy.WAIT);
        assertThat(WaitPolicy.of("MANUAL", false)).isEqualTo(WaitPolicy.WAIT);
        assertThat(WaitPolicy.of("PERIODIC", false)).isEqualTo(WaitPolicy.LOOK_ONCE);
        assertThat(WaitPolicy.of("PERIODIC", true)).isEqualTo(WaitPolicy.REOPEN);
        assertThat(WaitPolicy.of("DAILY", true)).isEqualTo(WaitPolicy.REOPEN);
    }

    @Test
    @DisplayName("표시 — SYNCED(이름 규칙) · 사진 받은 곳 = 사진 동기화 폴더")
    void labels() {
        SyncedFolderAcquirer a = acquirer(Map.of("voice.inbound.naming", "ORIGINAL"));

        assertThat(a.mode()).isEqualTo("SYNCED(ORIGINAL)");
        assertThat(a.photoSourceLabel(false)).isEqualTo("동기화 폴더(" + photo.toString().replace('\\', '/') + ")");
        assertThat(a.photoSourceLabel(true)).endsWith(" · SIM 검증");
    }
}
