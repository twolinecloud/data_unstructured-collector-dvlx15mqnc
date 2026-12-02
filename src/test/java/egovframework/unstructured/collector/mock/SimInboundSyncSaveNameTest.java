package egovframework.unstructured.collector.mock;

import egovframework.unstructured.collector.common.broker.MockXvarmBrokerClient;
import egovframework.unstructured.collector.common.config.VoiceDirState;
import egovframework.unstructured.collector.common.config.VoiceProperties;
import egovframework.unstructured.collector.common.inbound.InboundKey;
import egovframework.unstructured.collector.common.model.BatchWindow;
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
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * SAVE_NAME 규칙(ref/1203_수집쿼리_전달용.sql SAVE_FILE_NM) — 보라미가 MEET_… · PHOTO_… 이름으로 떨궈 주면
 * 접견 · 사진 배치가 그 이름으로 찾아 끝까지 통하는지 본다. DOC_ID 이름 파일은 더 이상 찾지 않는다.
 */
@SpringBootTest(properties = {
        "image.admin-db.url=jdbc:h2:mem:admin-sim-savename;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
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
        "voice.acquire.mode=SYNCED",
        "voice.source.xvarm-join=NONE",
        "voice.inbound.naming=SAVE_NAME",
        "voice.inbound.reconcile.budget-min=0",
        "unstructured.mock.dashboard.enabled=true",
        "unstructured.mock.daily.enabled=false"
})
@ActiveProfiles("local")
class SimInboundSyncSaveNameTest {

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    private static Path root;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) throws IOException {
        root = Files.createTempDirectory("siminbound-savename");
        registry.add("voice.dirs.base-dir", () -> root.toString().replace('\\', '/'));
    }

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
    @MockitoSpyBean
    private MockXvarmBrokerClient mockBroker;

    private Path todayMeet;
    private Path todayPhoto;

    @BeforeEach
    void setUp() throws IOException {
        Path meetDir = Path.of(dirs.receiveMeet());
        Path photoDir = Path.of(dirs.receivePhoto());
        for (Path d : List.of(meetDir, photoDir, Path.of(dirs.sortedMeet()), Path.of(dirs.sortedPhoto()))) {
            emptyDir(d);
        }
        Files.deleteIfExists(Path.of(dirs.work()).resolve("inbound/photo-missing.tsv"));
        idempotency.clearAll();
        imageSim.clean();
        String ymd = LocalDate.now(KST).format(DateTimeFormatter.BASIC_ISO_DATE);
        todayMeet = meetDir.resolve(ymd);
        todayPhoto = photoDir.resolve(ymd);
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

    private static List<String> names(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> s = Files.list(dir)) {
            return s.map(p -> p.getFileName().toString()).sorted().toList();
        }
    }

    @Test
    @DisplayName("접견 — 시뮬레이션 생성 → MEET_{교정번호}_{생성일}_{녹취키}_{공통파일 ID}.wav 로 놓이고 → 배치 7건 성공 · 성공 건 파일은 지움")
    void meetBySaveName() throws IOException {
        voiceSim.seed();
        List<VoiceTarget> ts = source.findMeetTargets(wide(), props.batch().speclMngSeCd(), 100).stream()
                .filter(t -> DummyTarget.SIMULATOR.ownsKey(t.idempotencyKey())).toList();
        assertThat(ts).hasSize(7).allSatisfy(t -> assertThat(t.cmmnFileId()).isNotBlank())
                .allSatisfy(t -> assertThat(t.occurredAt()).isNotNull());

        List<String> placed = names(todayMeet);
        assertThat(placed).hasSize(7).allSatisfy(n -> assertThat(n).startsWith("MEET_"));
        for (VoiceTarget t : ts) {
            assertThat(placed).contains(InboundKey.meet(t).placedName(props.inbound().naming(), "wav"))
                    .anyMatch(n -> n.contains("_" + InboundKey.regYmd(t.occurredAt()) + "_"));
            assertThat(placed).noneMatch(n -> n.startsWith(t.docId() + "."));
        }

        VoiceBatchResult r = voice.run(wide(), List.of(VoiceKind.MEET), "TEST", true);

        assertThat(r.targetCnt()).isEqualTo(7);
        assertThat(r.successCnt()).as("실패: %s", r.outcomes()).isEqualTo(7);
        assertThat(names(todayMeet)).as("성공 건 파일은 배치 끝에 지운다").isEmpty();
        verify(mockBroker, never()).extract(any(), any());
    }

    @Test
    @DisplayName("사진 — 시뮬레이션 생성 → PHOTO_{교정번호}_{생성일}_{순번}_{공통파일 ID}.jpg 로 최신 1장씩 놓이고 → 사진 배치 3건 성공")
    void photoBySaveName() throws IOException {
        imageSim.seed(3);

        List<String> placed = names(todayPhoto);
        assertThat(placed).hasSize(3).allSatisfy(n -> assertThat(n).startsWith("PHOTO_").contains("_2_").endsWith(".jpg")
                .matches("PHOTO_[^_]+_\\d{8}_2_[^_]+\\.jpg"));

        ImageCollectService.ImageRunResult r = image.run(new ImageCollectService.ImageRunRequest(null,
                ImageSimulationService.PREFIX, null, 2, false, 0L, "TEST", true, null, null));

        assertThat(r.success()).as("실패: %s", r.outcomes()).isEqualTo(3);
        assertThat(r.fail()).isZero();
        verify(mockBroker, never()).extractFile(any());
    }

    @Test
    @DisplayName("옛 이름({DOC_ID}.wav)으로 놓인 파일은 찾지 않는다 — 그 건은 COLLECT 실패 '동기화 폴더에 파일이 없다'")
    void docIdNamedFileIsNotPickedUp() throws IOException {
        voiceSim.seed();
        List<VoiceTarget> ts = source.findMeetTargets(wide(), props.batch().speclMngSeCd(), 100).stream()
                .filter(t -> DummyTarget.SIMULATOR.ownsKey(t.idempotencyKey())).toList();
        VoiceTarget first = ts.get(0);
        Path saveNamed = todayMeet.resolve(InboundKey.meet(first).placedName(props.inbound().naming(), "wav"));
        Files.move(saveNamed, todayMeet.resolve(first.docId() + ".wav"));

        VoiceBatchResult r = voice.run(wide(), List.of(VoiceKind.MEET), "TEST", true);

        assertThat(r.successCnt()).as("실패: %s", r.outcomes()).isEqualTo(ts.size() - 1);
        assertThat(r.outcomes()).filteredOn(o -> !o.isSuccess())
                .singleElement().satisfies(o -> assertThat(o.errMsg()).contains("동기화 폴더에 파일이 없다").contains("MEET_"));
    }
}
