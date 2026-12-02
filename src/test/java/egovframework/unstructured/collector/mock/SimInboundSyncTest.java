package egovframework.unstructured.collector.mock;

import egovframework.unstructured.collector.common.broker.MockXvarmBrokerClient;
import egovframework.unstructured.collector.common.config.VoiceDirState;
import egovframework.unstructured.collector.common.config.VoiceProperties;
import egovframework.unstructured.collector.common.inbound.InboundKey;
import egovframework.unstructured.collector.common.inbound.InboundKind;
import egovframework.unstructured.collector.common.inbound.SyncedFolderAcquirer;
import egovframework.unstructured.collector.common.inbound.SourceFileAcquirer;
import egovframework.unstructured.collector.common.model.BatchWindow;
import egovframework.unstructured.collector.common.model.FileProcOutcome;
import egovframework.unstructured.collector.common.model.VoiceKind;
import egovframework.unstructured.collector.common.model.VoiceTarget;
import egovframework.unstructured.collector.image.batch.ImageCollectService;
import egovframework.unstructured.collector.image.sim.ImageSimulationService;
import egovframework.unstructured.collector.voice.batch.IdempotencyGuard;
import egovframework.unstructured.collector.voice.batch.VoiceBatchResult;
import egovframework.unstructured.collector.voice.batch.VoiceCollectService;
import egovframework.unstructured.collector.voice.source.BoramiSourceClient;
import egovframework.unstructured.collector.voice.source.SimulationDataService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * 보라미 동기화 흉내(XVARM 제거 2-7) — 시뮬레이션 데이터를 만들면 동기화 폴더에 파일이 저절로 놓여 배치가 그대로 통하고,
 * 장애 흉내는 사유별로 그 건만 실패시키며, 다시 흉내 내면 찌꺼기를 치워 재실행이 통과하는지 본다.
 */
@SpringBootTest(properties = {
        "image.admin-db.url=jdbc:h2:mem:admin-sim-inbound;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
        "image.admin-db.username=sa",
        "image.admin-db.password=",
        "voice.source.mode=MOCK",
        "voice.broker.mode=MOCK",
        "voice.decrypt.mode=SKIP",
        "log-collector.enabled=false",
        "agent-connector.enabled=false",
        "voice.sim.seed-on-startup=false",
        "voice.sync.wait-timeout-sec=10",
        "voice.sync.stable-check-ms=20",
        // 동기화 폴더 방식 · XVARM 조인 없음(2-8 목표 설정) · 예산 0 = 한 번 보고 끝 · 자동 흉내는 기본(켜짐) 그대로
        "voice.acquire.mode=SYNCED",
        "voice.source.xvarm-join=NONE",
        "voice.inbound.reconcile.budget-min=0",
        "unstructured.mock.dashboard.enabled=true",
        "unstructured.mock.daily.enabled=false"
})
@ActiveProfiles("local")
class SimInboundSyncTest {

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    private static Path root;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) throws IOException {
        root = Files.createTempDirectory("siminbound");
        registry.add("voice.dirs.base-dir", () -> root.toString().replace('\\', '/'));
    }

    @Autowired
    private SimInboundSync sync;
    @Autowired
    private SimulationDataService voiceSim;
    @Autowired
    private ImageSimulationService imageSim;
    @Autowired
    private VoiceCollectService voice;
    @Autowired
    private ImageCollectService image;
    @Autowired
    private IdempotencyGuard idempotency;
    @Autowired
    private BoramiSourceClient source;
    @Autowired
    private VoiceProperties props;
    @Autowired
    private VoiceDirState dirs;
    @Autowired
    private SourceFileAcquirer acquirer;
    @Autowired
    private DummyDataService dummy;
    @MockitoSpyBean
    private MockXvarmBrokerClient mockBroker;

    private Path todayMeet;
    private Path todayPhoto;

    @BeforeEach
    void setUp() throws IOException {
        Path meetDir = Path.of(dirs.receiveMeet());
        Path photoDir = Path.of(dirs.receivePhoto());
        emptyDir(meetDir);
        emptyDir(photoDir);
        emptyDir(Path.of(dirs.sortedMeet()));
        emptyDir(Path.of(dirs.sortedPhoto()));
        Files.deleteIfExists(Path.of(dirs.work()).resolve("inbound/photo-missing.tsv"));
        idempotency.clearAll();
        imageSim.clean();
        String ymd = LocalDate.now(KST).format(DateTimeFormatter.BASIC_ISO_DATE);
        todayMeet = meetDir.resolve(ymd);
        todayPhoto = photoDir.resolve(ymd);
        clearInvocations(mockBroker);
    }

    @AfterEach
    void cleanAfter() {
        imageSim.clean();
    }

    private static void emptyDir(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) {
            return;
        }
        try (Stream<Path> s = Files.walk(dir)) {
            for (Path p : s.sorted(Comparator.reverseOrder()).toList()) {
                if (!p.equals(dir)) {
                    Files.delete(p);
                }
            }
        }
    }

    private static BatchWindow wide() {
        LocalDateTime now = LocalDateTime.now();
        return BatchWindow.manual(now.minusDays(2), now.plusDays(1));
    }

    /** 시뮬레이션 접견 대상(SIM-MEET-) — 시험 실행이 집는 것과 같다. */
    private List<VoiceTarget> simMeet() {
        List<VoiceTarget> ts = source.findMeetTargets(wide(), props.batch().speclMngSeCd(), 100).stream()
                .filter(t -> DummyTarget.SIMULATOR.ownsKey(t.idempotencyKey())).toList();
        assertThat(ts).as("시뮬레이션 접견 7건").hasSize(7);
        return ts;
    }

    private Path placedPath(VoiceTarget t) {
        return todayMeet.resolve(InboundKey.meet(t).placedName(props.inbound().naming(), "wav"));
    }

    private static Set<String> names(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) {
            return Set.of();
        }
        try (Stream<Path> s = Files.list(dir)) {
            return s.map(p -> p.getFileName().toString()).collect(java.util.stream.Collectors.toCollection(TreeSet::new));
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> part(Map<String, Object> run, String kind) {
        return (Map<String, Object>) run.get(kind);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> lastRun() {
        return (Map<String, Object>) sync.status().get("lastRun");
    }

    private static SimInboundSync.Request meetOnly(SimInboundSync.Faults faults) {
        return new SimInboundSync.Request(Set.of(InboundKind.MEET), null, null, null, null, DummyTarget.SIMULATOR, faults);
    }

    @Test
    @DisplayName("음성 시뮬레이션 생성 → 접견 7건이 {DOC_ID}.wav 로 오늘 날짜 폴더에 저절로 놓이고 → 배치 7건 성공 · 성공 건 파일은 지움 · 브로커 0회")
    void seedAutoPlacesMeetAndBatchSucceeds() {
        assertThat(acquirer).isInstanceOf(SyncedFolderAcquirer.class);
        voiceSim.seed();

        List<VoiceTarget> ts = simMeet();
        assertThat(ts).allSatisfy(t -> assertThat(placedPath(t)).as("생성 직후 놓였다").isRegularFile());
        Map<String, Object> last = lastRun();
        assertThat(last.get("trigger")).isEqualTo("AUTO:SIM_SEED");
        assertThat(last.get("target")).isEqualTo("SIMULATOR");
        assertThat(part(last, "meet").get("placed")).isEqualTo(7);
        assertThat(last).doesNotContainKey("photo");
        assertThat(last.toString()).as("결과에는 건수만 — DOC_ID 없음").doesNotContain(ts.get(0).docId());

        VoiceBatchResult r = voice.run(wide(), List.of(VoiceKind.MEET), "TEST", true);

        assertThat(r.targetCnt()).isEqualTo(7);
        assertThat(r.successCnt()).as("실패: %s", r.outcomes()).isEqualTo(7);
        assertThat(ts).allSatisfy(t -> assertThat(placedPath(t)).as("성공 건 파일은 배치 끝에 지운다").doesNotExist());
        verify(mockBroker, never()).extract(any(), any());
        verify(mockBroker, never()).extract(any());
    }

    @Test
    @DisplayName("장애 흉내 — 없음 · 크기 0 · 쓰는 중 · 같은 이름 둘 → 그 4건만 COLLECT 실패(사유별) · 다시 흉내 내면 찌꺼기를 치우고 → 재실행 4건 성공")
    void faultsThenCleanResync() throws IOException {
        voiceSim.seed();

        Map<String, Object> r1 = sync.sync(meetOnly(new SimInboundSync.Faults(1, 1, 1, 1, 0)), "MANUAL");
        Map<String, Object> m1 = part(r1, "meet");
        assertThat(m1.get("faultsMade")).isEqualTo(Map.of("MISSING", 1, "ZERO_BYTE", 1, "TEMP_NAME", 1, "AMBIGUOUS", 1));
        assertThat(m1.get("overwritten")).as("나머지 3건은 생성 때 놓인 자리에 덮어쓴다").isEqualTo(3);
        assertThat(names(todayMeet)).as("쓰는 중 이름").anySatisfy(n -> assertThat(n).endsWith(".part").doesNotStartWith("."));
        assertThat(names(todayMeet)).as("같은 이름 둘 — 확장자만 다른 것").anySatisfy(n -> assertThat(n).matches(".*[.](dat|bin)$"));

        VoiceBatchResult b1 = voice.run(wide(), List.of(VoiceKind.MEET), "TEST", true);

        assertThat(b1.successCnt()).as("실패: %s", b1.outcomes()).isEqualTo(3);
        assertThat(b1.failCnt()).isEqualTo(4);
        List<String> errs = b1.outcomes().stream().filter(o -> o.failedAt(FileProcOutcome.STEP_COLLECT))
                .map(FileProcOutcome::errMsg).toList();
        assertThat(errs).hasSize(4);
        assertThat(errs).filteredOn(e -> e.contains("동기화 폴더에 파일이 없다")).as("없음 · 쓰는 중 이름").hasSize(2);
        assertThat(errs).filteredOn(e -> e.contains("쓰기가 끝나지 않았다") && e.contains("크기 0")).hasSize(1);
        assertThat(errs).filteredOn(e -> e.contains("같은 이름의 파일이 둘 이상이다")).hasSize(1);

        Map<String, Object> r2 = sync.sync(meetOnly(null), "MANUAL");
        Map<String, Object> m2 = part(r2, "meet");
        assertThat(part(m2, "skipped").get("processed")).as("성공 3건은 처리됨 — 넣지 않는다").isEqualTo(3);
        assertThat(m2.get("placed")).as("없음 · 쓰는 중(임시 이름은 대조가 보지 않는다)").isEqualTo(2);
        assertThat(m2.get("overwritten")).as("크기 0 · 같은 이름 둘").isEqualTo(2);
        assertThat(m2.get("tidied")).as("같은 이름 둘의 다른 확장자를 치운다").isEqualTo(1);
        assertThat(names(todayMeet)).noneSatisfy(n -> assertThat(n).matches(".*[.](dat|bin)$"));

        VoiceBatchResult b2 = voice.run(wide(), List.of(VoiceKind.MEET), "TEST", true);

        assertThat(b2.successCnt()).as("실패: %s", b2.outcomes()).isEqualTo(4);
        assertThat(b2.skippedCnt()).isEqualTo(3);
        assertThat(b2.failCnt()).isZero();
    }

    @Test
    @DisplayName("정리 폴더에 지난 사본이 있어도 흉내는 수신 폴더에 놓는다(보라미는 늘 수신 폴더에 넣는다) → 배치는 수신 것을 옮겨 덮어쓰고 성공 뒤 지운다")
    void resyncPlacesIntoInboundEvenIfSortedCopyExists() throws IOException {
        voiceSim.seed();
        VoiceTarget t = simMeet().get(0);
        Path placed = placedPath(t);
        Path sortedCopy = Path.of(dirs.sortedMeet()).resolve(todayMeet.getFileName()).resolve(placed.getFileName());
        Files.createDirectories(sortedCopy.getParent());
        Files.move(placed, sortedCopy);   // 지난 배치가 옮겨 두고 실패한 것 흉내

        Map<String, Object> m = part(sync.sync(meetOnly(null), "MANUAL"), "meet");

        assertThat(m.get("placed")).as("수신 폴더에는 없었다 — 새로 놓는다").isEqualTo(1);
        assertThat(m.get("overwritten")).isEqualTo(6);
        assertThat(placed).isRegularFile();
        assertThat(sortedCopy).as("정리 폴더 사본은 건드리지 않는다").isRegularFile();

        VoiceBatchResult r = voice.run(wide(), List.of(VoiceKind.MEET), "TEST", true);

        assertThat(r.successCnt()).as("실패: %s", r.outcomes()).isEqualTo(7);
        assertThat(placed).doesNotExist();
        assertThat(sortedCopy).as("수신 것으로 덮어쓰고 성공 뒤 지웠다").doesNotExist();
    }

    @Test
    @DisplayName("바로잡기 — 없음 + 1초 뒤 → 흉내 직후엔 없고 잠시 뒤 놓인다(늦은 도착) · 대기 건수는 0 으로 돌아온다")
    void missingFixedLater() throws Exception {
        voiceSim.seed();
        Set<String> before = names(todayMeet);
        assertThat(before).hasSize(7);

        Map<String, Object> r = sync.sync(meetOnly(new SimInboundSync.Faults(1, 0, 0, 0, 1)), "MANUAL");

        assertThat(part(r, "meet").get("fixScheduled")).isEqualTo(1);
        Set<String> after = new TreeSet<>(names(todayMeet));
        assertThat(after).hasSize(6);
        Set<String> gone = new TreeSet<>(before);
        gone.removeAll(after);
        Path omitted = todayMeet.resolve(gone.iterator().next());
        long deadline = System.currentTimeMillis() + 10_000;
        while ((!Files.exists(omitted) || ((Number) sync.status().get("pendingFixes")).intValue() > 0)
                && System.currentTimeMillis() < deadline) {
            Thread.sleep(100);
        }
        assertThat(omitted).as("1초 뒤 바로잡기가 넣었다").isRegularFile();
        assertThat(sync.status().get("pendingFixes")).isEqualTo(0);
    }

    @Test
    @DisplayName("사진 시뮬레이션 생성 → 최신 사진 3장이 {DOC_ID}.jpg 로 저절로 놓이고 → 사진 배치 3건 성공(SIM 원문 대조) · 브로커 0회")
    void imageSeedAutoPlacesPhotos() {
        imageSim.seed(3);

        for (int i = 1; i <= 3; i++) {
            assertThat(todayPhoto.resolve("SIMIMGD%05d2.jpg".formatted(i))).as("최신(순번 2) 사진만").isRegularFile();
            assertThat(todayPhoto.resolve("SIMIMGD%05d1.jpg".formatted(i))).doesNotExist();
        }
        Map<String, Object> last = lastRun();
        assertThat(last.get("trigger")).isEqualTo("AUTO:IMAGE_SIM");
        assertThat(part(last, "photo").get("placed")).isEqualTo(3);

        ImageCollectService.ImageRunResult r = image.run(new ImageCollectService.ImageRunRequest(null,
                ImageSimulationService.PREFIX, null, 2, false, 0L, "TEST", true, null, null));

        assertThat(r.success()).as("실패: %s", r.outcomes()).isEqualTo(3);
        assertThat(r.fail()).isZero();
        verify(mockBroker, never()).extractFile(any());
    }

    @Test
    @DisplayName("더미 보존 기간 정리 — 지운 DMY 행의 동기화 파일(접견 · 사진)도 같이 치우고 남는 날짜의 파일은 그대로 · 초기화는 전부 치운다")
    void dummyPurgeRemovesPlacedFiles() throws IOException {
        LocalDate old = LocalDate.now(KST).minusDays(10);
        LocalDate recent = LocalDate.now(KST).minusDays(1);
        List<DummyDataType> types = List.of(DummyDataType.MEET, DummyDataType.IMAGE);
        try {
            dummy.generate(new DummyDataService.GenerateRequest(DummyTarget.DASHBOARD, types, old, 2, Map.of(), true, null));
            dummy.generate(new DummyDataService.GenerateRequest(DummyTarget.DASHBOARD, types, recent, 2, Map.of(), true, null));
            String oldMeet = "DMYDOC" + DummyKeys.ymd6(old);
            String oldPhoto = "DMYIMGD" + DummyKeys.ymd6(old);
            String newMeet = "DMYDOC" + DummyKeys.ymd6(recent);
            String newPhoto = "DMYIMGD" + DummyKeys.ymd6(recent);
            assertThat(countStartingWith(dirs.receiveMeet(), oldMeet)).as("생성 직후 옛 접견도 놓였다").isEqualTo(2);
            assertThat(countStartingWith(dirs.receivePhoto(), oldPhoto)).as("생성 직후 옛 사진도 놓였다").isEqualTo(2);

            Map<String, Object> p = dummy.purgeDashboardBefore(LocalDate.now(KST).minusDays(7));

            @SuppressWarnings("unchecked")
            Map<String, Object> files = (Map<String, Object>) p.get("files");
            assertThat(files).containsEntry("syncedMeet", 2).containsEntry("syncedPhoto", 2);
            assertThat(countStartingWith(dirs.receiveMeet(), oldMeet)).isZero();
            assertThat(countStartingWith(dirs.receivePhoto(), oldPhoto)).isZero();
            assertThat(countStartingWith(dirs.receiveMeet(), newMeet)).as("남는 날짜는 그대로").isEqualTo(2);
            assertThat(countStartingWith(dirs.receivePhoto(), newPhoto)).isEqualTo(2);
        } finally {
            dummy.cleanDashboard();
        }
        assertThat(countStartingWith(dirs.receiveMeet(), "DMY")).as("초기화는 DMY 동기화 파일을 전부 치운다").isZero();
        assertThat(countStartingWith(dirs.receivePhoto(), "DMY")).isZero();
    }

    private static long countStartingWith(String dir, String head) throws IOException {
        Path d = Path.of(dir);
        if (!Files.isDirectory(d)) {
            return 0;
        }
        try (Stream<Path> s = Files.walk(d)) {
            return s.filter(Files::isRegularFile).filter(f -> f.getFileName().toString().startsWith(head)).count();
        }
    }
}
