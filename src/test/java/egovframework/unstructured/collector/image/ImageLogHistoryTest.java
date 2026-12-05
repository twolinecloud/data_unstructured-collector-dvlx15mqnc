package egovframework.unstructured.collector.image;

import egovframework.unstructured.collector.batch.UnstructuredBatchService;
import egovframework.unstructured.collector.common.config.BoramiTableNames;
import egovframework.unstructured.collector.common.config.VoiceDirState;
import egovframework.unstructured.collector.common.inbound.InboundKind;
import egovframework.unstructured.collector.common.logging.FakeLogCollector;
import egovframework.unstructured.collector.common.model.BatchWindow;
import egovframework.unstructured.collector.common.model.VoiceKind;
import egovframework.unstructured.collector.common.util.InmatePidGenerator;
import egovframework.unstructured.collector.image.batch.ImageCollectService;
import egovframework.unstructured.collector.image.model.ImageStage;
import egovframework.unstructured.collector.image.sim.ImageSimulationService;
import egovframework.unstructured.collector.mock.DummyTarget;
import egovframework.unstructured.collector.mock.SimInboundSync;
import egovframework.unstructured.collector.voice.batch.IdempotencyGuard;
import egovframework.unstructured.collector.voice.batch.VoiceCollectService;
import egovframework.unstructured.collector.voice.source.SimulationDataService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 수용자 이미지 · 음성 처리 이력 — 로그 컬렉터 <b>T1 · T2 · T4</b> 적재(비정형 3단계 C05: COLLECT · ANALYZE · SEND/STORE).
 *
 * <p>진짜 로그 컬렉터는 PostgreSQL 전용이라 {@link FakeLogCollector}(실제 HTTP · H2 표)를 띄워 수집기가 보낸 그대로 받는다.
 * 로컬 H2(보라미 · Admin) · 전화/STT/에이전트 커넥터 MOCK · 복호화 REAL(테스트 키). 외부 주소는 테스트 속성으로 못 박는다
 * (Jenkins 는 dev 프로파일로 테스트한다). 데이터는 시험 픽스처(SIM)로 만들고, 실패는 의도적 실패 주입(시험 실행)이나
 * 실제 원인(동기화 폴더에 파일 없음 · 이미지가 아닌 파일)으로 낸다.</p>
 */
@SpringBootTest(properties = {
        "image.admin-db.url=jdbc:h2:mem:admin-imglog;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
        "image.admin-db.username=sa",
        "image.admin-db.password=",
        "voice.source.mode=MOCK",
        "voice.phone.mode=MOCK",
        "voice.stt.mode=MOCK",
        "voice.decrypt.mode=REAL",
        "agent-connector.mode=MOCK",
        "log-collector.enabled=true",
        "unstructured.admin.base-url=",
        "voice.batch.schedule-enabled=false",
        "voice.sim.seed-on-startup=false",
        "voice.sync.wait-timeout-sec=10",
        "voice.sync.stable-check-ms=20"
})
@ActiveProfiles("local")
class ImageLogHistoryTest {

    private static Path root;
    private static FakeLogCollector logc;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) throws Exception {
        root = Files.createTempDirectory("imglog");
        Path key = root.resolve("rvs_key.txt");
        Files.writeString(key, String.join("\n",
                "secretkey=LOCAL_TEST_KEY_0123456789abcdefg", "iv=0000000000000000", "algorithm=AES",
                "ciphermode=CBC", "padding=PKCS5Padding", "charset=UTF-8"));
        logc = FakeLogCollector.start();
        registry.add("log-collector.base-url", logc::baseUrl);
        registry.add("voice.dirs.base-dir", () -> root.toString().replace('\\', '/'));
        registry.add("voice.decrypt.rvs-key-path", key::toString);
    }

    @AfterAll
    static void stop() {
        logc.close();
    }

    @Autowired
    private ImageCollectService image;
    @Autowired
    private ImageSimulationService imageSim;
    @Autowired
    private SimulationDataService voiceSim;
    @Autowired
    private SimInboundSync inboundSync;
    @Autowired
    private UnstructuredBatchService unstructured;
    @Autowired
    private VoiceCollectService voice;
    @Autowired
    private IdempotencyGuard idempotency;
    @Autowired
    private InmatePidGenerator pid;
    @Autowired
    private VoiceDirState dirs;
    @Autowired
    private JdbcTemplate boramiJdbc;
    @Autowired
    private BoramiTableNames tables;
    @Autowired
    private egovframework.unstructured.collector.voice.batch.VerificationService verification;

    private static final LocalDate D = LocalDate.now().minusDays(1);

    @BeforeEach
    @AfterEach
    void clean() throws IOException {
        imageSim.clean();
        voiceSim.clean();
        boramiJdbc.update("DELETE FROM " + tables.irimPrbsBs() + " WHERE CORR_NO LIKE ?", ImageSimulationService.PREFIX + "%");
        idempotency.clearAll();
        emptyDir(Path.of(dirs.receivePhoto()));
        emptyDir(Path.of(dirs.receiveMeet()));
        logc.clear();
    }

    /** 동기화 폴더를 비운다 — 이 시험의 임시 ROOT 아래만. */
    private static void emptyDir(Path dir) throws IOException {
        Path d = dir.toAbsolutePath().normalize();
        if (!d.startsWith(root.toAbsolutePath().normalize())) {
            throw new IllegalStateException("시험 임시 ROOT 밖은 비우지 않는다 — " + d);
        }
        if (!Files.isDirectory(d)) {
            return;
        }
        try (Stream<Path> s = Files.walk(d)) {
            for (Path f : s.filter(Files::isRegularFile).toList()) {
                Files.deleteIfExists(f);
            }
        }
    }

    private static List<String> simCorrs(int n) {
        return IntStream.rangeClosed(1, n).mapToObj(ImageSimulationService::corrNo).toList();
    }

    /** SIM 사진 i 번 수용자의 최신 사진(순번 2) DOC_ID — {@link ImageSimulationService#seed} 규칙. */
    private static String simDocId(int i) {
        return "SIMIMGD%05d2".formatted(i);
    }

    /** 수용자기본에 현재 수용자(수용상태 Y)로 넣는다 — 실제 수집(접두 없음)은 현재 수용자의 사진만 본다. */
    private void activeInmates(List<String> corrs) {
        for (String c : corrs) {
            boramiJdbc.update("INSERT INTO " + tables.irimPrbsBs() + " (CORR_NO, ACMD_STTUS_CD) VALUES (?, 'Y')", c);
        }
    }

    /** 보라미 동기화 흉내가 사진 동기화 폴더에 넣어 둔 파일({DOC_ID}.jpg). */
    private Path placedPhoto(String docId) throws IOException {
        try (Stream<Path> s = Files.walk(Path.of(dirs.receivePhoto()))) {
            return s.filter(p -> p.getFileName().toString().equals(docId + ".jpg")).findFirst().orElseThrow();
        }
    }

    /** 보라미 동기화 흉내로 SIM 사진을 사진 동기화 폴더에 다시 넣는다. */
    private void placePhotos() {
        inboundSync.sync(new SimInboundSync.Request(Set.of(InboundKind.PHOTO), null, null, null, null, DummyTarget.SIMULATOR, null), "TEST");
    }

    private Map<String, Object> t1(String execId) {
        return logc.rows("SELECT * FROM tb_batch_exec_log WHERE exec_id = ?", execId).get(0);
    }

    private Map<String, Map<String, Object>> t2(String execId) {
        return logc.rows("SELECT * FROM tb_batch_step_log WHERE exec_id = ? ORDER BY step_seq", execId).stream()
                .collect(Collectors.toMap(r -> (String) r.get("step_type_cd"), Function.identity()));
    }

    /** T4 — 가명ID → 행. */
    private Map<String, Map<String, Object>> t4ByPid(String execId) {
        return logc.rows("SELECT * FROM tb_file_proc_log WHERE exec_id = ?", execId).stream()
                .collect(Collectors.toMap(r -> (String) r.get("inmate_pid"), Function.identity()));
    }

    private static long n(Map<String, Object> row, String col) {
        return ((Number) row.get(col)).longValue();
    }

    @Test
    @DisplayName("이미지 수집(접두 실행 = 시험) — T1(TEST_BATCH · TST 채번) · T2 3단계(COLLECT·ANALYZE·STORE 건수) · T4 사진 1장 = 1행(단계 · 상태 · 경로 · 가명ID)")
    void imageRunWritesT1T2T4() {
        imageSim.seed(4);
        List<String> corrs = simCorrs(4);
        // 의도적 실패 주입 — 수신(수집) · 복호화(분석) · DB 매핑(저장) 한 건씩
        Map<String, ImageStage> inject = Map.of(corrs.get(1), ImageStage.ACQUIRE, corrs.get(2), ImageStage.DECRYPT,
                corrs.get(3), ImageStage.MAP);
        Map<String, String> stepOf = Map.of(corrs.get(1), "COLLECT", corrs.get(2), "ANALYZE", corrs.get(3), "STORE");

        ImageCollectService.ImageRunResult r = image.run(new ImageCollectService.ImageRunRequest(null, ImageSimulationService.PREFIX,
                null, 2, false, 0L, "API", true, null, inject));
        assertThat(r.execId()).as("로그 컬렉터가 채번한 실행 ID — 접두 실행은 늘 시험 실행").matches("\\d{8}TST\\d{3}");
        assertThat(r.injectedFail()).isEqualTo(3);

        Map<String, Object> b = t1(r.execId());
        assertThat(b.get("job_id")).isEqualTo("TEST_BATCH");
        assertThat(b.get("job_nm")).isEqualTo(ImageCollectService.JOB_NM + "(시험)");
        assertThat(b.get("data_type_cd")).isEqualTo("UNSTRUCTURED");
        assertThat(b.get("exec_type_cd")).isEqualTo("MANUAL");
        assertThat(b.get("target_to_dtm")).as("이미지는 수집 구간이 없다 — 음성 워터마크에 끼지 않게 비운다").isNull();
        assertThat(b.get("exec_sts_cd")).isEqualTo("PARTIAL");
        assertThat(n(b, "target_cnt")).isEqualTo(4);
        assertThat(n(b, "success_cnt")).isEqualTo(1);
        assertThat(n(b, "fail_cnt")).isEqualTo(3);

        Map<String, Map<String, Object>> steps = t2(r.execId());
        // 이미지의 마지막 단계는 STORE(저장 · 매핑) — 외부 클라우드로 보내지 않는다(2026-10-16, PL 확인). SEND 는 남기지 않는다
        assertThat(steps.keySet()).containsExactlyInAnyOrder("COLLECT", "ANALYZE", "STORE");
        assertThat(List.of(n(steps.get("COLLECT"), "in_cnt"), n(steps.get("COLLECT"), "out_cnt"), n(steps.get("COLLECT"), "err_cnt")))
                .containsExactly(4L, 3L, 1L);
        assertThat(List.of(n(steps.get("ANALYZE"), "in_cnt"), n(steps.get("ANALYZE"), "out_cnt"), n(steps.get("ANALYZE"), "err_cnt")))
                .containsExactly(3L, 2L, 1L);
        assertThat(List.of(n(steps.get("STORE"), "in_cnt"), n(steps.get("STORE"), "out_cnt"), n(steps.get("STORE"), "err_cnt")))
                .containsExactly(2L, 1L, 1L);
        assertThat(steps.values()).allMatch(s -> "PARTIAL".equals(s.get("step_sts_cd")));
        assertThat(n(steps.get("COLLECT"), "step_seq")).isEqualTo(1);
        assertThat(n(steps.get("STORE"), "step_seq")).as("수집기가 보내는 순번(진짜 로그 컬렉터는 체인 밖이라 뒤로 다시 매긴다)").isEqualTo(4);

        Map<String, Map<String, Object>> t4 = t4ByPid(r.execId());
        assertThat(t4).hasSize(4);
        for (String corr : corrs) {
            Map<String, Object> row = t4.get(pid.of(corr));
            assertThat(row).as("가명ID 로 남는다 — 교정번호 원문이 아니다 %s", corr).isNotNull();
            assertThat((String) row.get("rec_file_id")).as("이미지 공통파일ID(사진 원본 키)").startsWith("SIMIMGF").endsWith("2");
            String step = stepOf.get(corr);
            if (step == null) {
                assertThat(row.get("proc_sts_cd")).isEqualTo("SUCCESS");
                assertThat(row.get("step_type_cd")).isEqualTo("STORE");
                assertThat((String) row.get("file_path")).as("저장한 사진의 폴더").contains("/image/" + corr);
                assertThat((String) row.get("file_nm")).endsWith(".jpg");
                assertThat(n(row, "file_size")).isPositive();
                assertThat(row.get("err_stack")).isNull();
            } else {
                assertThat(row.get("proc_sts_cd")).isEqualTo("FAIL");
                assertThat(row.get("step_type_cd")).isEqualTo(step);
                assertThat((String) row.get("err_stack")).as("실패 단계는 V16 컬럼과 함께 ERR_STACK 에도(V16 전 컬렉터 호환)")
                        .startsWith("[DATA] [" + step + "] ").contains("의도적 실패(주입)");
                assertThat(row.get("file_nm")).as("저장 못 했으니 원본 파일명").isEqualTo(corr + "_2.jpg");
            }
        }
    }

    @Test
    @DisplayName("이미지 재처리(긴급 재처리) — 원배치를 같은 EXEC_ID 로 다시 연다: 새 배치 없음 · 실패했던 2건이 원배치 T4 에서 SUCCESS 로 · T1 성공")
    void imageReprocessReopensOrigin() throws IOException {
        imageSim.seed(4);
        List<String> corrs = simCorrs(4);
        activeInmates(corrs);
        // 원배치의 실제 실패 2건 — 동기화 폴더에 사진이 없다(수집) · 받은 파일이 이미지가 아니다(분석)
        Files.delete(placedPhoto(simDocId(2)));
        Files.write(placedPhoto(simDocId(3)), "not an image".getBytes(StandardCharsets.UTF_8));

        ImageCollectService.ImageRunResult first = image.run(new ImageCollectService.ImageRunRequest(corrs, null, null, 2, false,
                0L, "SCHEDULER", false, false, null));
        assertThat(first.execId()).as("실제 수집(접두 없음) — UNS 채번").matches("\\d{8}UNS\\d{3}");
        Map<String, Object> b0 = t1(first.execId());
        assertThat(b0.get("job_id")).isEqualTo("IMAGE_COLLECT");
        assertThat(b0.get("job_nm")).isEqualTo(ImageCollectService.JOB_NM);
        assertThat(b0.get("exec_type_cd")).isEqualTo("SCHEDULED");
        assertThat(b0.get("exec_sts_cd")).isEqualTo("PARTIAL");
        assertThat(n(b0, "fail_cnt")).isEqualTo(2);
        Map<String, Map<String, Object>> t4 = t4ByPid(first.execId());
        assertThat(t4.get(pid.of(corrs.get(1))).get("step_type_cd")).as("사진 미도착").isEqualTo("COLLECT");
        assertThat(t4.get(pid.of(corrs.get(2))).get("step_type_cd")).as("이미지가 아닌 파일").isEqualTo("ANALYZE");
        int batchesBefore = logc.rows("SELECT * FROM tb_batch_exec_log").size();

        // 사진이 제대로 도착했다 — 남은 실패 파일을 치우고 보라미 동기화(흉내)가 다시 넣는다
        emptyDir(Path.of(dirs.receivePhoto()));
        placePhotos();

        UnstructuredBatchService.Plan p = unstructured.planReprocess(first.execId(), "UNSTRUCTURED", "ANALYZE");
        assertThat(p.imageOnly()).as("원배치가 이미지 배치 — 이미지를 다시 돈다").isTrue();
        AtomicReference<String> again = new AtomicReference<>();
        String summary = unstructured.execute(p, (id, fromCollector) -> again.set(id));
        assertThat(again.get()).as("접수 응답은 누른 배치 그대로").isEqualTo(first.execId());
        assertThat(summary).contains("긴급 재처리 체인").contains(first.execId());
        assertThat(logc.rows("SELECT * FROM tb_batch_exec_log")).as("새 배치를 만들지 않는다").hasSize(batchesBefore);

        Map<String, Object> b = t1(first.execId());
        assertThat(b.get("trigger_by")).isEqualTo("ADMIN/reprocess:" + first.execId());
        assertThat(b.get("exec_sts_cd")).isEqualTo("SUCCESS");
        assertThat(n(b, "fail_cnt")).isZero();
        List<Map<String, Object>> rows = logc.rows("SELECT * FROM tb_file_proc_log WHERE exec_id = ?", first.execId());
        assertThat(rows).as("같은 파일 행을 마지막 상태로 덮어쓴다 — 늘지 않는다").hasSize(4)
                .allMatch(r -> "SUCCESS".equals(r.get("proc_sts_cd")));

        // 해결된 배치를 또 누르면 — 이미 처리됨으로 거절, 아무것도 돌지 않는다
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> unstructured.planReprocess(first.execId(), "UNSTRUCTURED", "ANALYZE"))
                .isInstanceOf(egovframework.unstructured.collector.batch.UserFacingRejection.class);
    }

    @Test
    @DisplayName("음성 T1 대상 건수 — 앞선 배치가 이미 처리해 건너뛴 건은 빼고 센다(성공률 = 성공 ÷ 이번 대상 · 개발계 TST004 50% 회귀)")
    void voiceT1TargetExcludesAlreadyProcessed() {
        BatchWindow w = BatchWindow.manual(D.atStartOfDay(), D.plusDays(1).atStartOfDay());
        voiceSim.seedPerf(0, 3);   // 어제 전화 3건
        voice.run(w, List.of(VoiceKind.PHONE), "SCHEDULER", false);   // 지금 있는 전화 건을 모두 처리(멱등 표식)

        voiceSim.seedPerf(0, 5);   // 다시 만든다 — 같은 키 3건(처리 표식이 남음) + 새 2건
        var r = voice.run(w, List.of(VoiceKind.PHONE), "SCHEDULER", false);

        assertThat(r.skippedCnt()).as("앞 배치가 끝낸 건은 건너뜀").isGreaterThanOrEqualTo(3);
        Map<String, Object> b = t1(r.execId());
        assertThat(n(b, "target_cnt")).as("대상 = 이번에 새로 들어온 2건").isEqualTo(2);
        assertThat(n(b, "success_cnt")).isEqualTo(2);
        assertThat(b.get("exec_sts_cd")).isEqualTo("SUCCESS");
    }

    @Test
    @DisplayName("음성 T4 도 단계 코드를 싣는다 — 성공 SEND · 실패는 실패한 단계(ERR_STACK 에도 [단계])")
    void voiceT4CarriesStepType() throws IOException {
        voiceSim.seedPerf(3, 0);   // 어제 접견 3건 — 보라미 동기화(흉내)가 녹음을 동기화 폴더에 넣는다
        // 한 건은 녹음이 오지 않았다 — 수집(COLLECT) 실패
        List<Path> placed;
        try (Stream<Path> s = Files.walk(Path.of(dirs.receiveMeet()))) {
            placed = s.filter(Files::isRegularFile).sorted().toList();
        }
        assertThat(placed).as("접견 3건의 녹음이 동기화 폴더에 있다").hasSize(3);
        Files.delete(placed.get(0));

        var r = voice.run(BatchWindow.manual(D.atStartOfDay(), D.plusDays(1).atStartOfDay()), List.of(VoiceKind.MEET), "SCHEDULER", false);
        List<Map<String, Object>> t4 = logc.rows("SELECT * FROM tb_file_proc_log WHERE exec_id = ?", r.execId());
        assertThat(t4).hasSize(3);
        assertThat(t4).filteredOn(x -> "SUCCESS".equals(x.get("proc_sts_cd"))).hasSize(2)
                .allSatisfy(x -> assertThat(x.get("step_type_cd")).isEqualTo("SEND"));
        assertThat(t4).filteredOn(x -> "FAIL".equals(x.get("proc_sts_cd"))).singleElement()
                .satisfies(x -> {
                    assertThat(x.get("step_type_cd")).isEqualTo("COLLECT");
                    assertThat((String) x.get("err_stack")).as("ERR_STACK 에도 [단계]").matches("(?s)\\[[A-Z]+] \\[COLLECT] .*");
                });
        assertThat(t2(r.execId()).keySet()).containsExactlyInAnyOrder("COLLECT", "ANALYZE", "DEIDENT", "SEND");

        // T4 단계별 이력 — 로그 컬렉터 GET …/file-procs 를 실제 HTTP 로 읽는다
        Map<String, Object> st = verification.t4Steps(r.execId());
        assertThat(st).containsEntry("available", true).containsEntry("source", "COLUMN");
        @SuppressWarnings("unchecked")
        Map<String, Map<String, Long>> byStep = (Map<String, Map<String, Long>>) st.get("byStep");
        assertThat(byStep.keySet()).containsExactly("COLLECT", "SEND");
        assertThat(byStep.get("COLLECT")).containsEntry("FAIL", 1L);
        assertThat(byStep.get("SEND")).containsEntry("SUCCESS", 2L);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) st.get("rows");
        assertThat(rows).hasSize(3).allSatisfy(x -> assertThat(x.get("stepSource")).isEqualTo("COLUMN"));
        @SuppressWarnings("unchecked")
        Map<String, Object> db = (Map<String, Object>) verification.db(r.execId()).get("t4Steps");
        assertThat(db).as("검증 조회에도 같은 단계별 이력이 실린다").containsEntry("available", true);
    }

    @Test
    @DisplayName("접두 실행(SIMIMG…)은 시험 데이터 전용 — 늘 TEST_BATCH(TST 채번) · 작업명 '(시험)'")
    void simImageRunIsTestBatch() {
        imageSim.seed(2);
        ImageCollectService.ImageRunResult r = image.run(new ImageCollectService.ImageRunRequest(null, ImageSimulationService.PREFIX,
                null, 2, false, 0L, "API", null, true, null));
        assertThat(r.execId()).matches("\\d{8}TST\\d{3}");
        Map<String, Object> b = t1(r.execId());
        assertThat(b.get("job_id")).isEqualTo("TEST_BATCH");
        assertThat(b.get("job_nm")).isEqualTo(ImageCollectService.JOB_NM + "(시험)");
        assertThat(b.get("exec_sts_cd")).isEqualTo("SUCCESS");
        assertThat(logc.rows("SELECT * FROM tb_file_proc_log WHERE exec_id = ?", r.execId())).hasSize(2);
        imageSim.clean();
    }
}
