package egovframework.unstructured.collector.image;

import com.fasterxml.jackson.databind.ObjectMapper;
import egovframework.unstructured.collector.common.config.VoiceDirState;
import egovframework.unstructured.collector.image.batch.ImageCollectService;
import egovframework.unstructured.collector.image.model.ImageOutcome;
import egovframework.unstructured.collector.image.seed.TestImageSeeder;
import egovframework.unstructured.collector.image.store.InmatePhotoRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * N차 초기 적재(arrivedOnly) — 전산과가 며칠에 나눠 떨군 사진을 그날 도착분만 처리한다.
 *
 * <p>안 온 수용자는 기다리지 않고 실패 · T4 · 미도착 장부로 남기지 않으며 {@code notArrived} 로만 센다. 다음 회차에 나머지가 오면
 * 이미 받은 건은 건너뛰고 새로 온 건만 처리해 {@code notArrived} 가 0 이 된다. 샘플 검증은 성공 건의 매핑 행 · 저장 파일 · 형식을 다시 본다.</p>
 */
@SpringBootTest(properties = {
        "image.admin-db.url=jdbc:h2:mem:admin-arrived-only;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
        "image.admin-db.username=sa",
        "image.admin-db.password=",
        "image.chunk-size=2",
        "voice.source.mode=DIRECT_JDBC", "voice.source.direct-db.url=" + egovframework.unstructured.collector.common.config.BoramiTestDb.URL, "voice.source.direct-db.username=" + egovframework.unstructured.collector.common.config.BoramiTestDb.USER,
        "voice.decrypt.mode=REAL",
        "log-collector.enabled=false",
        "agent-connector.enabled=false",
        "voice.sync.wait-timeout-sec=10",
        "voice.sync.stable-check-ms=20",
        // 예산이 있어도 N차 실행은 기다리지 않아야 한다 — 일부러 길게 둔다(기다리면 시험이 끝나지 않는다)
        "voice.inbound.reconcile.budget-min=30",
        "voice.fixture.inbound-sync-auto=false"
})
@ActiveProfiles("local")
class ImageArrivedOnlyE2ETest {

    private static Path root;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) throws Exception {
        root = Files.createTempDirectory("imagearrived");
        Path key = root.resolve("rvs_key.txt");
        Files.writeString(key, String.join("\n",
                "secretkey=LOCAL_TEST_KEY_0123456789abcdefg", "iv=0000000000000000", "algorithm=AES",
                "ciphermode=CBC", "padding=PKCS5Padding", "charset=UTF-8"));
        registry.add("voice.dirs.base-dir", () -> root.toString().replace('\\', '/'));
        registry.add("voice.decrypt.rvs-key-path", key::toString);
    }

    @Autowired
    private ImageCollectService collect;
    @Autowired
    private TestImageSeeder seeder;
    @Autowired
    private InmatePhotoRepository photos;
    @Autowired
    private VoiceDirState dirs;
    @Autowired
    private ObjectMapper om;

    private Path photoDir;
    private String today;

    @BeforeEach
    void setUp() throws IOException {
        seeder.clean();
        photoDir = Path.of(dirs.receivePhoto());
        emptyDir(photoDir);
        emptyDir(Path.of(dirs.sortedPhoto()));
        Files.deleteIfExists(ledgerFile());
        today = LocalDate.now(ZoneId.of("Asia/Seoul")).format(DateTimeFormatter.BASIC_ISO_DATE);
    }

    @AfterEach
    void cleanAfter() {
        seeder.clean();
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
        return TestImageSeeder.corrNo(i);
    }

    private static String docId(int i) {
        return "FXTIMGD%05d2".formatted(i);
    }

    /** 전산과 회차 흉내 — 생성기 원본을 오늘 날짜 폴더에 {DOC_ID}.jpg 로 놓는다. */
    private void place(int i) throws IOException {
        Path src = seeder.originalDir().resolve(corrNo(i) + "_2.jpg");
        Path dst = photoDir.resolve(today).resolve(docId(i) + ".jpg");
        Files.createDirectories(dst.getParent());
        Files.copy(src, dst, StandardCopyOption.REPLACE_EXISTING);
    }

    /** N차 실행 — 시험 데이터라 접두(FXT)로 고른다(운영은 접두 없이 현재 수용자 전원). */
    private ImageCollectService.ImageRunResult runArrivedOnly(Integer sampleCheck) {
        return collect.run(new ImageCollectService.ImageRunRequest(null, null, 2, false, "TEST", true, null, true, sampleCheck));
    }

    private static ImageOutcome outcome(ImageCollectService.ImageRunResult r, int i) {
        return r.outcomes().stream().filter(o -> corrNo(i).equals(o.corrNo())).findFirst().orElseThrow();
    }

    @Test
    @DisplayName("1회차 — 도착한 2명만 처리 · 안 온 3명은 기다리지 않고 실패 · 장부 없이 notArrived · 샘플 검증 기본 5(성공 2건)")
    void firstRoundProcessesArrivedOnly() throws IOException {
        seeder.seed(5);
        place(1);
        place(4);
        long t0 = System.currentTimeMillis();

        ImageCollectService.ImageRunResult r = runArrivedOnly(null);

        assertThat(System.currentTimeMillis() - t0).as("예산 30분이어도 기다리지 않는다").isLessThan(60_000L);
        assertThat(r.arrivedOnly()).isTrue();
        assertThat(r.scanned()).isEqualTo(5);
        assertThat(r.success()).as("결과: %s", r.outcomes()).isEqualTo(2);
        assertThat(r.fail()).as("안 온 건은 실패가 아니다").isZero();
        assertThat(r.notArrived()).isEqualTo(3);
        assertThat(r.noDocId()).isZero();
        assertThat(r.total()).as("대상 = 처리한 건만").isEqualTo(2);
        assertThat(r.outcomes()).extracting(ImageOutcome::corrNo).containsExactlyInAnyOrder(corrNo(1), corrNo(4));
        assertThat(ledger()).as("N차 실행은 미도착 장부에 적지 않는다").doesNotContain(docId(2)).doesNotContain(docId(3))
                .doesNotContain(docId(5));
        assertThat(photos.find(corrNo(1))).isNotEmpty();
        assertThat(photos.find(corrNo(2))).isEmpty();
        assertThat(r.inbound()).contains("N차 초기 적재");

        assertThat(r.sampleCheck()).isNotNull();
        assertThat(r.sampleCheck().requested()).isEqualTo(5);
        assertThat(r.sampleCheck().checked()).as("성공이 2건이라 2건만 본다").isEqualTo(2);
        assertThat(r.sampleCheck().ok()).isEqualTo(2);
        assertThat(r.sampleCheck().items()).allSatisfy(it -> {
            assertThat(it.get("ok")).isEqualTo(true);
            assertThat(it.get("format")).isEqualTo("JPG");
            assertThat((List<?>) it.get("problems")).isEmpty();
        });
        assertThat(collect.progress().get("notArrived")).isEqualTo(3);
    }

    @Test
    @DisplayName("2회차 — 이미 받은 건은 건너뛰고 새로 온 건만 처리 · 모두 오면 notArrived 0")
    void nextRoundSkipsDoneAndFinishes() throws IOException {
        seeder.seed(3);
        place(1);
        ImageCollectService.ImageRunResult first = runArrivedOnly(0);
        assertThat(first.success()).isEqualTo(1);
        assertThat(first.notArrived()).isEqualTo(2);
        assertThat(first.sampleCheck().checked()).as("sampleCheck=0 이면 보지 않는다").isZero();

        place(2);
        place(3);
        ImageCollectService.ImageRunResult second = runArrivedOnly(1);

        assertThat(second.success()).as("결과: %s", second.outcomes()).isEqualTo(2);
        assertThat(second.skipped()).as("1회차에 받은 건 — 변경 없음").isEqualTo(1);
        assertThat(outcome(second, 1).errMsg()).contains("변경 없음");
        assertThat(second.notArrived()).as("모두 왔다 — 초기 적재 끝").isZero();
        assertThat(second.fail()).isZero();
        assertThat(second.sampleCheck().checked()).isEqualTo(1);
        assertThat(second.sampleCheck().ok()).isEqualTo(1);
    }

    @Test
    @DisplayName("도착했지만 사진이 아닌 파일은 실패로 드러난다 — 미도착과 섞이지 않는다")
    void arrivedButBrokenIsFailure() throws IOException {
        seeder.seed(3);
        place(1);
        Path broken = photoDir.resolve(today).resolve(docId(2) + ".jpg");
        Files.write(broken, "not an image".getBytes(StandardCharsets.UTF_8));

        ImageCollectService.ImageRunResult r = runArrivedOnly(null);

        assertThat(r.success()).as("결과: %s", r.outcomes()).isEqualTo(1);
        assertThat(r.fail()).isEqualTo(1);
        assertThat(outcome(r, 2).isFail()).isTrue();
        assertThat(r.notArrived()).as("3번만 안 왔다").isEqualTo(1);
        assertThat(r.noDocId()).isZero();
        assertThat(r.scanned()).isEqualTo(3);
        assertThat(r.sampleCheck().checked()).as("샘플은 성공 건에서만").isEqualTo(1);
    }

    @Test
    @DisplayName("샘플 검증이 저장 파일 손상을 잡는다 — 이미지가 아니면 문제로 남긴다")
    void sampleCheckDetectsBrokenFile() throws IOException {
        seeder.seed(1);
        place(1);
        ImageCollectService.ImageRunResult r = runArrivedOnly(0);
        ImageOutcome o = outcome(r, 1);
        Files.write(Path.of(o.photoPath()), new byte[]{1, 2, 3, 4, 5, 6, 7, 8});

        ImageCollectService.SampleCheck c = collect.verifySamples(List.of(o), 3);

        assertThat(c.checked()).isEqualTo(1);
        assertThat(c.ok()).isZero();
        assertThat(c.items().get(0).get("problems").toString()).contains("이미지가 아님").contains("저장 파일 크기");
    }

    @Test
    @DisplayName("요청 본문 JSON — arrivedOnly · sampleCheck 를 읽고, 예전 본문({} · corrNos)도 그대로 읽는다")
    void requestJson() throws Exception {
        ImageCollectService.ImageRunRequest a = om.readValue("{\"arrivedOnly\":true,\"sampleCheck\":7}",
                ImageCollectService.ImageRunRequest.class);
        assertThat(a.arrivedOnly()).isTrue();
        assertThat(a.sampleCheck()).isEqualTo(7);
        ImageCollectService.ImageRunRequest b = om.readValue("{}", ImageCollectService.ImageRunRequest.class);
        assertThat(b.arrivedOnly()).isNull();
        assertThat(b.sampleCheck()).isNull();
        ImageCollectService.ImageRunRequest c = om.readValue("{\"corrNos\":[\"A1\"],\"force\":true}",
                ImageCollectService.ImageRunRequest.class);
        assertThat(c.corrNos()).containsExactly("A1");
        assertThat(c.force()).isTrue();
    }
}
