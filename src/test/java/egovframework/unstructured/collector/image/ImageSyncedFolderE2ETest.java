package egovframework.unstructured.collector.image;

import egovframework.unstructured.collector.common.broker.MockXvarmBrokerClient;
import egovframework.unstructured.collector.common.config.BoramiTableNames;
import egovframework.unstructured.collector.common.config.VoiceDirState;
import egovframework.unstructured.collector.common.inbound.InboundKey;
import egovframework.unstructured.collector.common.inbound.InboundKind;
import egovframework.unstructured.collector.common.inbound.SourceFileAcquirer;
import egovframework.unstructured.collector.common.inbound.SyncedFolderAcquirer;
import egovframework.unstructured.collector.image.batch.ImageCollectService;
import egovframework.unstructured.collector.image.model.ImageOutcome;
import egovframework.unstructured.collector.image.model.ImageStage;
import egovframework.unstructured.collector.image.sim.ImageSimulationService;
import egovframework.unstructured.collector.image.store.InmatePhotoRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * 사진 동기화 폴더 방식 전 구간(2-4 · 2-5 · 계획서 3.3 통합) — H2 + 임시 폴더에 <b>미리 놓은 사진</b>으로 배치를 돌린다.
 *
 * <p>청크(여기선 2명)마다 받을 건만 대조하고 대기 예산은 배치 하나가 같이 쓰는지, 못 받은 건은 장부에 적혀 다음 실행에서 한 번만 보는지
 * ((가)/(나) 두 무리), 성공 · 변경 없음 건의 동기화 파일은 배치 끝에 DOC_ID 단위로 지우고 같은 사진을 쓰는 건이 하나라도 실패하면
 * 남기는지, 일부만 본 실행은 지우지 않는지, 폴더를 못 읽으면 기다리지 않는지, 이 경로에서 브로커가 한 번도 불리지 않는지 본다.</p>
 */
@SpringBootTest(properties = {
        "image.admin-db.url=jdbc:h2:mem:admin-synced-photo;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
        "image.admin-db.username=sa",
        "image.admin-db.password=",
        "image.chunk-size=2",
        "voice.source.mode=MOCK",
        "voice.broker.mode=MOCK",
        "voice.decrypt.mode=REAL",
        "log-collector.enabled=false",
        "agent-connector.enabled=false",
        "voice.sim.seed-on-startup=false",
        "voice.sync.wait-timeout-sec=10",
        "voice.sync.stable-check-ms=20",
        // 동기화 폴더 방식 · XVARM 조인 없음(2-8 목표 설정) · 예산 0 = 한 번 보고 끝(시험이 30분을 기다리지 않게)
        "voice.acquire.mode=SYNCED",
        "voice.source.xvarm-join=NONE",
        "voice.inbound.reconcile.budget-min=0",
        // 파일은 시험이 직접 놓고 뺀다 — 시뮬레이션 생성 뒤 자동 동기화 흉내(SimInboundSync · 2-7)를 끈다
        "voice.sim.inbound-sync-auto=false"
})
@ActiveProfiles("local")
class ImageSyncedFolderE2ETest {

    private static Path root;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) throws Exception {
        root = Files.createTempDirectory("imagesynced");
        Path key = root.resolve("rvs_key.txt");
        Files.writeString(key, String.join("\n",
                "secretkey=LOCAL_TEST_KEY_0123456789abcdefg", "iv=0000000000000000", "algorithm=AES",
                "ciphermode=CBC", "padding=PKCS5Padding", "charset=UTF-8"));
        registry.add("voice.dirs.base-dir", () -> root.toString().replace('\\', '/'));
        registry.add("voice.decrypt.rvs-key-path", key::toString);
    }

    @MockitoSpyBean
    private SourceFileAcquirer acquirer;
    @MockitoSpyBean
    private MockXvarmBrokerClient mockBroker;
    @Autowired
    private ImageCollectService collect;
    @Autowired
    private ImageSimulationService sim;
    @Autowired
    private InmatePhotoRepository photos;
    @Autowired
    private JdbcTemplate boramiJdbc;
    @Autowired
    private BoramiTableNames tables;
    @Autowired
    private VoiceDirState dirs;
    @Autowired
    private egovframework.unstructured.collector.image.controller.ImageController imageController;

    private Path photoDir;
    private Path sortedDir;
    private String today;

    @BeforeEach
    void setUp() throws IOException {
        sim.clean();
        photoDir = Path.of(dirs.receivePhoto());
        sortedDir = Path.of(dirs.sortedPhoto());
        assertThat(photoDir).as("SYNCED 면 기동 때 사진 동기화 폴더를 만든다").isDirectory();
        assertThat(sortedDir).as("후처리 정리 폴더도 만든다").isDirectory();
        emptyDir(photoDir);
        emptyDir(sortedDir);
        Files.deleteIfExists(ledgerFile());
        today = LocalDate.now(ZoneId.of("Asia/Seoul")).format(DateTimeFormatter.BASIC_ISO_DATE);
        clearInvocations(acquirer, mockBroker);
    }

    @AfterEach
    void cleanAfter() {
        sim.clean();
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

    private Path ledgerFile() {
        return Path.of(dirs.work()).resolve("inbound/photo-missing.tsv");
    }

    private String ledger() throws IOException {
        return Files.exists(ledgerFile()) ? Files.readString(ledgerFile(), StandardCharsets.UTF_8) : "";
    }

    private static String corrNo(int i) {
        return ImageSimulationService.corrNo(i);
    }

    /** 시뮬레이션 수용자 i 의 최신 사진(순번 2) DOC_ID. */
    private static String docId(int i) {
        return "SIMIMGD%05d2".formatted(i);
    }

    /** 보라미 동기화 흉내 — 생성기 원본을 오늘 날짜 폴더에 {DOC_ID}.jpg 로 놓는다. */
    private Path place(int i) throws IOException {
        Path src = sim.originalDir().resolve(corrNo(i) + "_2.jpg");
        Path dst = photoDir.resolve(today).resolve(docId(i) + ".jpg");
        Files.createDirectories(dst.getParent());
        Files.copy(src, dst, StandardCopyOption.REPLACE_EXISTING);
        return dst;
    }

    /** 후처리로 옮긴 자리 — 정리 폴더의 오늘 날짜 폴더(수신 날짜 폴더 이름 그대로). */
    private Path sorted(int i) {
        return sortedDir.resolve(today).resolve(docId(i) + ".jpg");
    }

    private ImageCollectService.ImageRunResult runSim(Map<String, ImageStage> inject) {
        return collect.run(new ImageCollectService.ImageRunRequest(null, ImageSimulationService.PREFIX, null, 2, false,
                0L, "TEST", true, null, inject));
    }

    private static ImageOutcome outcome(ImageCollectService.ImageRunResult r, int i) {
        return r.outcomes().stream().filter(o -> corrNo(i).equals(o.corrNo())).findFirst().orElseThrow();
    }

    @Test
    @DisplayName("정상 4 · 미도착 1 — 청크 셋이 예산 하나 · 성공 건 파일은 배치 끝에 지움 · 미도착은 장부(DOC_ID 만) · filekey 상대 경로 · 브로커 0회")
    void normalMissingSharedBudgetCleanup() throws IOException {
        assertThat(acquirer).isInstanceOf(SyncedFolderAcquirer.class);
        sim.seed(5);
        List<Path> placed = new ArrayList<>();
        for (int i = 1; i <= 4; i++) {
            placed.add(place(i));
        }
        Path old = photoDir.resolve("20200101/OLD.jpg");
        Files.createDirectories(old.getParent());
        Files.write(old, new byte[]{1, 2, 3});
        Files.setLastModifiedTime(old, FileTime.from(Instant.parse("2020-01-01T00:00:00Z")));

        ImageCollectService.ImageRunResult r = runSim(null);

        assertThat(r.success()).as("실패: %s", r.outcomes()).isEqualTo(4);
        assertThat(r.fail()).isEqualTo(1);
        ImageOutcome miss = outcome(r, 5);
        assertThat(miss.failedAt()).isEqualTo(ImageStage.ACQUIRE);
        assertThat(miss.errMsg()).contains("동기화 폴더에 파일이 없다 — " + docId(5) + ".* · 한 번 확인 · 기다리지 않음");
        assertThat(photos.find(corrNo(1)).get("filekey")).as("매핑 filekey = base-dir 상대 경로(계획서 2.3.3 1안) · 후처리로 옮긴 정리 폴더")
                .isEqualTo("photo/" + today + "/" + docId(1) + ".jpg");
        assertThat(placed).allSatisfy(p -> assertThat(p).as("수신 폴더에서는 옮겼다").doesNotExist());
        assertThat(List.of(sorted(1), sorted(2), sorted(3), sorted(4)))
                .allSatisfy(p -> assertThat(p).as("성공 건의 정리 폴더 파일은 배치 끝에 지운다").doesNotExist());
        assertThat(old).as("보관 기간 청소").doesNotExist();
        assertThat(old.getParent()).doesNotExist();
        assertThat(ledger()).contains(docId(5)).doesNotContain(corrNo(5)).doesNotContain(docId(1));
        verify(acquirer, times(1)).openBudget(any());
        verify(acquirer, times(3)).prepare(eq(InboundKind.PHOTO), any(), any(), any(), any(), any());
        verify(mockBroker, never()).extractFile(any());
        verify(mockBroker, never()).extract(any(), any());
        assertThat(r.inbound()).contains("대조 3회(청크)").contains("미도착 장부 1건").contains("끝난 사진 4건")
                .contains("끝난 건 파일 4개 지움").contains("보관 기간 청소 1개").contains("빈 날짜 폴더 1개");
        assertThat(r.stages()).anySatisfy(s -> {
            assertThat(s.get("key")).isEqualTo("INBOUND");
            assertThat(((Number) s.get("count")).intValue()).isEqualTo(3);
        });

        // 상태 API(2-6) — 사진 동기화 폴더 칸 · 미도착 장부 건수 · 이름은 싣지 않는다
        Map<String, Object> st = imageController.status();
        @SuppressWarnings("unchecked")
        Map<String, Object> inbound = (Map<String, Object>) st.get("inbound");
        assertThat(inbound.get("used")).isEqualTo(true);
        assertThat(st.get("acquire")).isEqualTo(inbound.get("mode"));
        assertThat(inbound.get("missLedger")).isEqualTo(1);
        @SuppressWarnings("unchecked")
        Map<String, Object> folder = (Map<String, Object>) inbound.get("photo");
        assertThat(folder.get("readable")).isEqualTo(true);
        assertThat(folder.get("files")).as("성공 4개는 지웠고 미도착 1은 파일이 없다").isEqualTo(0);
        assertThat(inbound.toString()).doesNotContain(docId(5));
    }

    @Test
    @DisplayName("다음 실행 — 전에도 없던 건은 한 번만 본다((나) 무리) · 변경 없음 건에 같은 사진이 다시 오면 지운다")
    @SuppressWarnings("unchecked")
    void knownMissLooksOnceAndUnchangedFileCleaned() throws IOException {
        sim.seed(3);
        place(1);
        place(2);
        ImageCollectService.ImageRunResult first = runSim(null);
        assertThat(first.fail()).isEqualTo(1);
        assertThat(ledger()).contains(docId(3));
        Path again = place(1);   // 보라미가 같은 사진을 다시 넣었다
        clearInvocations(acquirer);

        ImageCollectService.ImageRunResult second = runSim(null);

        assertThat(second.skipped()).as("변경 없음 2").isEqualTo(2);
        assertThat(outcome(second, 3).errMsg()).contains("동기화 폴더에 파일이 없다 — " + docId(3) + ".* · 한 번 확인 · 기다리지 않음");
        ArgumentCaptor<Collection<InboundKey>> wait = ArgumentCaptor.forClass(Collection.class);
        ArgumentCaptor<Collection<InboundKey>> once = ArgumentCaptor.forClass(Collection.class);
        verify(acquirer).prepare(eq(InboundKind.PHOTO), wait.capture(), once.capture(), any(), any(), any());
        assertThat(wait.getValue()).as("변경 없음 건은 대조하지 않는다").isEmpty();
        assertThat(once.getValue()).extracting(InboundKey::docId).containsExactly(docId(3));
        assertThat(again).as("변경 없음 건의 사진도 지운다").doesNotExist();
        assertThat(second.inbound()).contains("한 번만 본 1건");
    }

    @Test
    @DisplayName("같은 사진(DOC_ID)을 두 수용자가 쓴다 — 하나라도 실패면 남기고, 모두 끝나면(성공 · 변경 없음) 지운다")
    void sharedDocIdDeletedOnlyWhenAllDone() throws IOException {
        sim.seed(3);
        boramiJdbc.update("UPDATE " + tables.smsmCmfiBs() + " SET DOC_ID = ? WHERE CMMN_FILE_ID = ?", docId(1), "SIMIMGF000022");
        Path shared = place(1);
        Path own = place(3);

        ImageCollectService.ImageRunResult r = runSim(Map.of(corrNo(2), ImageStage.MAP));

        assertThat(r.success()).as("실패: %s", r.outcomes()).isEqualTo(2);
        assertThat(outcome(r, 2).injected()).isTrue();
        assertThat(shared).as("두 건이 쓰는 파일을 한 번만 옮겼다").doesNotExist();
        assertThat(sorted(1)).as("같은 사진을 쓰는 건이 실패했다 — 정리 폴더에 남겨 다시 읽게 한다").exists();
        assertThat(own).doesNotExist();
        assertThat(sorted(3)).doesNotExist();

        ImageCollectService.ImageRunResult again = runSim(null);

        assertThat(outcome(again, 2).isSuccess()).as("실패: %s", again.outcomes()).isTrue();
        assertThat(sorted(1)).as("이번엔 그 사진을 쓰는 건이 모두 끝났다").doesNotExist();
    }

    @Test
    @DisplayName("일부만 본 실행(상한 지정)은 끝난 건도 지우지 않는다 — 같은 사진을 쓰는 다른 수용자를 못 봤을 수 있다")
    void partialRunKeepsFiles() throws IOException {
        sim.seed(2);
        Path p1 = place(1);

        ImageCollectService.ImageRunResult r = collect.run(new ImageCollectService.ImageRunRequest(null,
                ImageSimulationService.PREFIX, 1, 2, false, 0L, "TEST", true, null, null));

        assertThat(r.success()).as("실패: %s", r.outcomes()).isEqualTo(1);
        assertThat(p1).as("수신 폴더에서는 옮겼다").doesNotExist();
        assertThat(sorted(1)).as("끝난 건도 정리 폴더에 남긴다").exists();
        assertThat(r.inbound()).contains("끝난 건 안 지움(일부만 본 실행)").contains("끝난 건 파일 0개 지움");
    }

    @Test
    @DisplayName("사진 동기화 폴더를 못 읽으면 기다리지 않고 받을 건만 실패 — 미도착 장부에는 적지 않는다")
    void unreadableFolderFailsWithoutLedger() throws IOException {
        sim.seed(2);
        Files.delete(photoDir);
        try {
            ImageCollectService.ImageRunResult r = runSim(null);

            assertThat(r.fail()).isEqualTo(2);
            assertThat(r.outcomes()).allSatisfy(o -> assertThat(o.errMsg()).contains("동기화 폴더를 읽을 수 없다"));
            assertThat(ledger()).doesNotContain(docId(1)).doesNotContain(docId(2));
            assertThat(r.inbound()).contains("폴더를 읽지 못함").contains("보관 기간 청소 못 함")
                    .as("청소하지 못했는데 '청소 0개' 로 적지 않는다").doesNotContain("보관 기간 청소 0개");
        } finally {
            Files.createDirectories(photoDir);
        }
    }
}
