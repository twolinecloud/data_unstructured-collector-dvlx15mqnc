package egovframework.unstructured.collector.image;

import egovframework.unstructured.collector.common.config.BoramiTableNames;
import egovframework.unstructured.collector.common.config.SourcePoolPeak;
import egovframework.unstructured.collector.common.config.VoiceDirState;
import egovframework.unstructured.collector.common.inbound.InboundKind;
import egovframework.unstructured.collector.common.decrypt.MediaDecryptor;
import egovframework.unstructured.collector.image.batch.ImageCollectService;
import egovframework.unstructured.collector.image.config.AdminDb;
import egovframework.unstructured.collector.image.controller.ImagePhotoFileController;
import egovframework.unstructured.collector.image.model.ImageOutcome;
import egovframework.unstructured.collector.image.model.ImageStage;
import egovframework.unstructured.collector.image.sim.ImageSimulationService;
import egovframework.unstructured.collector.image.store.InmatePhotoRepository;
import egovframework.unstructured.collector.image.store.PhotoFileLocator;
import egovframework.unstructured.collector.mock.DummyTarget;
import egovframework.unstructured.collector.mock.SimInboundSync;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import javax.imageio.ImageIO;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 수용자 이미지 파이프라인 — 보라미 조회(사진 → 공통파일 DOC_ID) → 사진 동기화 폴더에서 확보 → 이미지 확인(사진 평문 정책 · 복호화 안 함)
 * → 저장 → Admin DB 매핑.
 *
 * <p>로컬 H2(보라미 · Admin) · 동기화 폴더 파일은 보라미 동기화 흉내가 SIM 생성 때 넣는다 · 복호화 REAL(테스트 키) — 음성 복호화가 REAL 이어도 사진은 평문이다
 * ({@code image.decrypt=SKIP} 기본 · 예전 동작은 {@code ImagePipelineEncYnTest}). SIM 데이터는 수용자마다 사진 2장(순번 1·2)과
 * 사진 아닌 이미지 1장(구분 '2', 순번 3)이라 <b>순번 2</b>가 골라져야 맞다.</p>
 *
 * <p><b>Admin DB 는 여기서 H2 로 못 박는다</b> — Jenkins 빌드는 dev 프로파일이 켜진 채 테스트를 돌려
 * {@code application-dev.yml} 의 개발계 Admin DB 주소를 읽는다(빌드 에이전트에서는 그 호스트가 풀리지 않아
 * 2026-09-29 첫 빌드가 UnknownHost 로 실패했다). 테스트 속성은 프로파일 설정보다 우선한다.</p>
 */
@SpringBootTest(properties = {
        "image.admin-db.url=jdbc:h2:mem:admin-test;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
        "image.admin-db.username=sa",
        "image.admin-db.password=",
        "voice.source.mode=MOCK",
        "voice.decrypt.mode=REAL",
        "log-collector.enabled=false",
        "agent-connector.enabled=false",
        "voice.sim.seed-on-startup=false",
        "voice.sync.wait-timeout-sec=10",
        "voice.sync.stable-check-ms=20"
})
@ActiveProfiles("local")
class ImagePipelineTest {

    private static Path root;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) throws Exception {
        root = Files.createTempDirectory("imagepipe");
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
    private ImageSimulationService sim;
    @Autowired
    private InmatePhotoRepository photos;
    @Autowired
    private AdminDb adminDb;
    @Autowired
    private SourcePoolPeak pools;
    @Autowired
    private JdbcTemplate boramiJdbc;
    @Autowired
    private BoramiTableNames tables;
    @Autowired
    private PhotoFileLocator photoFiles;
    @Autowired
    private VoiceDirState dirs;
    @Autowired
    private SimInboundSync inboundSync;

    @BeforeEach
    void clean() {
        sim.clean();
    }

    @AfterEach
    void cleanAfter() {
        sim.clean();
    }

    private ImageCollectService.ImageRunResult runSim(boolean force) {
        return collect.run(new ImageCollectService.ImageRunRequest(null, ImageSimulationService.PREFIX, null, 2, force,
                0L, "TEST", true, null, null));
    }

    /** 보라미 동기화 흉내로 SIM 최신 사진을 사진 동기화 폴더에 다시 넣는다 — 성공 건 파일은 배치 끝에 지워지므로. */
    private void placePhotos() {
        inboundSync.sync(new SimInboundSync.Request(Set.of(InboundKind.PHOTO), null, null, null, null, DummyTarget.SIMULATOR, null), "TEST");
    }

    /** 보라미 동기화 흉내가 사진 동기화 폴더에 넣어 둔 파일({DOC_ID}.jpg). */
    private Path placedPhoto(String docId) throws IOException {
        try (Stream<Path> s = Files.walk(Path.of(dirs.receivePhoto()))) {
            return s.filter(p -> p.getFileName().toString().equals(docId + ".jpg")).findFirst().orElseThrow();
        }
    }

    /** 사진 동기화 폴더(수신 · 후처리 정리)에 남은 SIM 사진 파일 이름. */
    private List<String> syncedPhotoNames() throws IOException {
        List<String> names = new ArrayList<>();
        for (String dir : List.of(dirs.receivePhoto(), dirs.sortedPhoto())) {
            Path d = Path.of(dir);
            if (Files.isDirectory(d)) {
                try (Stream<Path> s = Files.walk(d)) {
                    s.filter(Files::isRegularFile).map(p -> p.getFileName().toString())
                            .filter(n -> n.startsWith("SIMIMGD")).forEach(names::add);
                }
            }
        }
        return names;
    }

    @Test
    @DisplayName("3명 — 최신 사진(순번 2)을 받아 그대로 저장하고, 매핑 3행 · 원문과 같은 이미지")
    void collectsLatestPhotoPerInmate() throws Exception {
        sim.seed(3);
        List<String> placed = List.of("SIMIMGD000012.jpg", "SIMIMGD000022.jpg", "SIMIMGD000032.jpg");
        assertThat(syncedPhotoNames()).as("시딩 직후 보라미 동기화 흉내가 최신 사진을 넣었다").containsAll(placed);

        ImageCollectService.ImageRunResult r = runSim(false);

        assertThat(r.total()).isEqualTo(3);
        assertThat(r.success()).as("실패: %s", r.outcomes()).isEqualTo(3);
        assertThat(r.inserted()).isEqualTo(3);
        List<Map<String, Object>> rows = photos.listByPrefix(ImageSimulationService.PREFIX, 10);
        assertThat(rows).hasSize(3);
        assertThat(rows).allSatisfy(m -> {
            assertThat(((Number) m.get("image_sn")).intValue()).as("구분 1 중 최신 — 순번 2").isEqualTo(2);
            assertThat(Files.isRegularFile(Path.of((String) m.get("photo_path")))).isTrue();
            assertThat(m.get("file_ext")).isEqualTo("jpg");
        });
        // 받은 그대로 저장했다 — 저장된 사진이 시딩한 원문과 같고, 실제로 이미지로 읽힌다
        Map<String, String> paths = rows.stream().collect(Collectors.toMap(m -> (String) m.get("corr_no"), m -> (String) m.get("photo_path")));
        assertThat(sim.verifyPlain(paths)).hasSize(3).containsOnlyKeys(paths.keySet()).doesNotContainValue(false);
        assertThat(ImageIO.read(Path.of(paths.values().iterator().next()).toFile())).isNotNull();
        // 단계 — 건마다 이미지 확인(복호화 단계)·저장·매핑이 한 번씩, 문서ID 조회는 청크마다 한 번(3명 = 청크 1개),
        //   조회는 청크 1개 + 끝을 확인하는 0건 조회 1번 = 2번(청크 크기 기본 2,000 · 0건이 나올 때까지 돈다)
        Map<String, Number> counts = r.stages().stream().collect(Collectors.toMap(s -> (String) s.get("key"), s -> (Number) s.get("count")));
        assertThat(counts.get(ImageStage.DECRYPT.name()).intValue()).isEqualTo(3);
        assertThat(counts.get(ImageStage.MAP.name()).intValue()).isEqualTo(3);
        assertThat(counts.get(ImageStage.QUERY.name()).intValue()).isEqualTo(2);
        assertThat(counts.get(ImageStage.DOC_ID.name()).intValue()).isEqualTo(1);
        // 끝난 건의 동기화 파일은 배치 끝에 지운다 — 받은 3건은 수신 · 정리 폴더 어디에도 남지 않는다
        assertThat(syncedPhotoNames()).doesNotContainAnyElementsOf(placed);
    }

    @Test
    @DisplayName("사진 평문 정책(기본 image.decrypt=SKIP) — 복호화 REAL 이어도 더미 원본은 평문 .jpg · 메타 'N', 저장 사진 = 받은 바이트 그대로")
    void plainPolicyStoresReceivedBytesAsIs() throws Exception {
        sim.seed(2);
        String corr = ImageSimulationService.corrNo(1);
        Path original = sim.originalDir().resolve(corr + "_2.jpg");
        assertThat(original).isRegularFile();
        assertThat(sim.originalDir().resolve(corr + "_2.jpg.enc")).doesNotExist();
        assertThat(boramiJdbc.queryForList("SELECT DISTINCT CMMN_FILE_ENC_YN FROM " + tables.smsmCmfiBs()
                + " WHERE CMMN_FILE_ID LIKE 'SIMIMGF%'", String.class)).containsExactly("N");

        ImageCollectService.ImageRunResult r = runSim(false);

        assertThat(r.success()).as("실패: %s", r.outcomes()).isEqualTo(2);
        Path stored = Path.of((String) photos.find(corr).get("photo_path"));
        assertThat(Files.readAllBytes(stored)).as("받은 그대로 저장").isEqualTo(Files.readAllBytes(original));
    }

    @Test
    @DisplayName("사진 평문 정책에 원천이 암호문(메타 'Y')이면 그 건만 '복호화' 단계 실패 · 매핑 없음 — 안내에 평문 정책 · 원천 표시")
    void plainPolicyFailsEncryptedSourceOnly() throws Exception {
        sim.seed(2);
        String corr = ImageSimulationService.corrNo(1);
        // 보라미가 암호문을 넣었다 — 동기화 폴더의 그 파일을 암호문으로 바꾼다
        Path placed = placedPhoto("SIMIMGD000012");
        Files.write(placed, MediaDecryptor.fromKeyFile(root.resolve("rvs_key.txt")).encrypt(Files.readAllBytes(placed)));
        boramiJdbc.update("UPDATE " + tables.smsmCmfiBs() + " SET CMMN_FILE_ENC_YN = 'Y' WHERE CMMN_FILE_ID = ?", "SIMIMGF000012");

        ImageCollectService.ImageRunResult r = runSim(false);

        assertThat(r.success()).isEqualTo(1);
        ImageOutcome failed = r.outcomes().stream().filter(o -> "FAIL".equals(o.status())).findFirst().orElseThrow();
        assertThat(failed.corrNo()).isEqualTo(corr);
        assertThat(failed.failedAt()).isEqualTo(ImageStage.DECRYPT);
        assertThat(failed.errMsg()).contains("사진은 평문으로 받는다").contains("CMMN_FILE_ENC_YN=Y");
        assertThat(photos.find(corr)).as("이미지가 아닌 파일은 매핑하지 않는다").isEmpty();
    }

    @Test
    @DisplayName("다시 돌리면 변경 없음으로 건너뛰고, force 면 다시 받아 UPDATED")
    void skipsUnchangedAndForceUpdates() {
        sim.seed(2);
        runSim(false);

        ImageCollectService.ImageRunResult again = runSim(false);
        assertThat(again.skipped()).isEqualTo(2);
        assertThat(again.outcomes()).allSatisfy(o -> assertThat(o.errMsg()).contains("변경 없음"));

        placePhotos();   // force 는 다시 받는다 — 성공 건 파일은 첫 실행 끝에 지웠다
        ImageCollectService.ImageRunResult forced = runSim(true);
        assertThat(forced.success()).isEqualTo(2);
        assertThat(forced.updated()).isEqualTo(2);
    }

    @Test
    @DisplayName("같은 순번이라도 DOC_ID 가 바뀌면 다시 받아 UPDATED — 매핑의 DOC_ID 도 새 값")
    void docIdChangeRedownloads() {
        sim.seed(2);
        assertThat(runSim(false).success()).isEqualTo(2);
        String corr = ImageSimulationService.corrNo(1);
        // 공통파일이 새 문서를 가리킨다 — 보라미 동기화 흉내가 새 DOC_ID 이름으로 사진을 다시 넣는다
        boramiJdbc.update("UPDATE " + tables.smsmCmfiBs() + " SET DOC_ID = ? WHERE CMMN_FILE_ID = ?", "SIMIMGD900012", "SIMIMGF000012");
        placePhotos();

        ImageCollectService.ImageRunResult again = runSim(false);

        assertThat(again.success()).as("실패: %s", again.outcomes()).isEqualTo(1);
        assertThat(again.updated()).isEqualTo(1);
        assertThat(again.skipped()).isEqualTo(1);
        assertThat(photos.find(corr).get("doc_id")).isEqualTo("SIMIMGD900012");
        assertThat(photos.findMapped(corr)).get().extracting(InmatePhotoRepository.Mapped::docId).isEqualTo("SIMIMGD900012");
    }

    @Test
    @DisplayName("옛 사진(순번이 더 작은 것)은 매핑을 덮지 않는다 — STALE")
    void staleDoesNotOverwrite() {
        sim.seed(1);
        runSim(false);
        String corr = ImageSimulationService.corrNo(1);

        InmatePhotoRepository.MapResult res = photos.upsert(new InmatePhotoRepository.PhotoRow(
                corr, 1, "OLD", "OLDDOC", "old-key", "/old/path.jpg", 1L, "jpg", "TEST-OLD"));

        assertThat(res).isEqualTo(InmatePhotoRepository.MapResult.STALE);
        assertThat(((Number) photos.find(corr).get("image_sn")).intValue()).isEqualTo(2);
        assertThat(photos.find(corr).get("photo_path")).isNotEqualTo("/old/path.jpg");
    }

    @Test
    @DisplayName("수집한 사진을 파일 API(챗봇 연동)로 받으면 저장 파일과 같은 바이트 · image/jpeg — 실제 매핑 경로가 경로 검사를 통과한다")
    void servesCollectedPhotoThroughFileApi() throws Exception {
        sim.seed(1);
        runSim(false);
        String corr = ImageSimulationService.corrNo(1);
        Path stored = Path.of((String) photos.find(corr).get("photo_path"));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new ImagePhotoFileController(photoFiles)).build();

        mvc.perform(get("/api/v1/image/photos/{corrNo}/file", corr))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.IMAGE_JPEG))
                .andExpect(content().bytes(Files.readAllBytes(stored)));
        mvc.perform(get("/api/v1/image/photos/{corrNo}/file", ImageSimulationService.corrNo(9)))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("PHOTO_REF 일괄 반영 — 수용자 기본에 있는 수용자만, 값이 다를 때만")
    void syncsPhotoRef() {
        sim.seed(2);
        runSim(false);
        String corr = ImageSimulationService.corrNo(1);
        String inmate = adminDb.table(AdminDb.INMATE_TABLE);
        adminDb.jdbc().update("INSERT INTO " + inmate + " (corr_no, prsr_nm) VALUES (?, ?)", corr, "시뮬레이션");
        try {
            assertThat(photos.syncPhotoRef()).isEqualTo(1);
            assertThat(adminDb.jdbc().queryForObject("SELECT photo_ref FROM " + inmate + " WHERE corr_no = ?", String.class, corr))
                    .isEqualTo(photos.find(corr).get("photo_path"));
            assertThat(photos.syncPhotoRef()).as("이미 같으면 바꾸지 않는다").isZero();
        } finally {
            adminDb.jdbc().update("DELETE FROM " + inmate + " WHERE corr_no = ?", corr);
        }
    }

    @Test
    @DisplayName("실제 수집(접두 없음)은 수용상태로 거른다 — 수용자기본에 없는 SIM 행은 집지 않는다")
    void realRunExcludesSimRows() {
        sim.seed(2);

        ImageCollectService.ImageRunResult r = collect.run(new ImageCollectService.ImageRunRequest(
                null, null, 50, 2, false, 0L, "TEST", true, null, null));

        assertThat(r.outcomes()).noneSatisfy(o -> assertThat(o.corrNo()).startsWith(ImageSimulationService.PREFIX));
        assertThat(photos.stats(ImageSimulationService.PREFIX).get("sim")).isEqualTo(0L);
    }

    @Test
    @DisplayName("의도적 실패 주입은 시험 실행에서만 — 실제 수집 요청으로는 켤 수 없다")
    void injectionOnlyInTestRun() {
        sim.seed(2);
        Map<String, ImageStage> inject = Map.of(ImageSimulationService.corrNo(1), ImageStage.MAP);

        ImageCollectService.ImageRunResult r = collect.run(new ImageCollectService.ImageRunRequest(
                null, ImageSimulationService.PREFIX, null, 2, false, 0L, "API", false, null, inject));

        assertThat(r.success()).isEqualTo(2);
        assertThat(r.injectedFail()).isZero();
    }

    @Test
    @DisplayName("멱등성 — 의도적 실패 3건(수신 · 복호화 · 저장) → 재실행(force · 전체 UPSERT) 으로 실패분은 신규 · 성공분은 갱신, 키 중복 0")
    void rerunRecoversInjectedFailures() {
        sim.seed(10);
        Map<String, ImageStage> inject = Map.of(ImageSimulationService.corrNo(2), ImageStage.ACQUIRE,
                ImageSimulationService.corrNo(5), ImageStage.DECRYPT, ImageSimulationService.corrNo(8), ImageStage.SAVE);

        ImageCollectService.ImageRunResult first = collect.run(new ImageCollectService.ImageRunRequest(
                null, ImageSimulationService.PREFIX, null, 4, false, 0L, "TEST", true, null, inject));
        assertThat(first.fail()).isEqualTo(3);
        assertThat(first.injectedFail()).isEqualTo(3);
        assertThat(first.inserted()).isEqualTo(7);
        assertThat(first.failByStage()).containsOnlyKeys("ACQUIRE", "DECRYPT", "SAVE");
        assertThat(photos.stats(ImageSimulationService.PREFIX).get("sim")).isEqualTo(7L);

        placePhotos();   // 성공 건 파일은 배치 끝에 지워졌다 — 다시 받으려면 동기화 폴더에 있어야 한다
        ImageCollectService.ImageRunResult again = runSim(true);

        assertThat(again.inserted()).as("실패했던 3건은 신규").isEqualTo(3);
        assertThat(again.updated()).as("성공했던 7건은 키 중복 없이 UPSERT").isEqualTo(7);
        assertThat(again.fail()).isZero();
        assertThat(again.dupKeyFail()).isZero();
        assertThat(photos.stats(ImageSimulationService.PREFIX).get("sim")).isEqualTo(10L);
    }

    @Test
    @DisplayName("DB 매핑 단계 의도적 실패는 커밋 전 롤백 — 매핑 없음 · 풀 반납, 재실행은 실패분만 신규 · 나머지는 변경 없음으로 건너뛴다")
    void mapFailureRollsBackAndRerunSkipsRest() {
        sim.seed(6);
        Map<String, ImageStage> inject = Map.of(ImageSimulationService.corrNo(1), ImageStage.MAP,
                ImageSimulationService.corrNo(3), ImageStage.MAP, ImageSimulationService.corrNo(5), ImageStage.MAP);

        ImageCollectService.ImageRunResult first = collect.run(new ImageCollectService.ImageRunRequest(
                null, ImageSimulationService.PREFIX, null, 3, false, 0L, "TEST", true, null, inject));
        assertThat(first.injectedFail()).isEqualTo(3);
        assertThat(first.failByStage()).containsEntry("MAP", 3);
        assertThat(photos.stats(ImageSimulationService.PREFIX).get("sim")).as("롤백 — 주입 3건은 매핑이 없다").isEqualTo(3L);
        assertThat(pools.state().get("returned")).as("롤백 뒤에도 커넥션 반납").isEqualTo(true);

        placePhotos();
        ImageCollectService.ImageRunResult again = runSim(false);

        assertThat(again.inserted()).isEqualTo(3);
        assertThat(again.skipped()).as("이미 매핑된 3건은 변경 없음으로 건너뜀").isEqualTo(3);
        assertThat(again.updated()).isZero();
        assertThat(photos.stats(ImageSimulationService.PREFIX).get("sim")).isEqualTo(6L);
    }
}
