package egovframework.unstructured.collector.voice.batch;

import egovframework.unstructured.collector.common.broker.MockXvarmBrokerClient;
import egovframework.unstructured.collector.common.config.VoiceDirState;
import egovframework.unstructured.collector.common.config.VoiceProperties;
import egovframework.unstructured.collector.common.inbound.SourceFileAcquirer;
import egovframework.unstructured.collector.common.inbound.SyncedFolderAcquirer;
import egovframework.unstructured.collector.common.model.BatchWindow;
import egovframework.unstructured.collector.common.model.FileProcOutcome;
import egovframework.unstructured.collector.common.model.ProcStatus;
import egovframework.unstructured.collector.common.model.VoiceKind;
import egovframework.unstructured.collector.common.model.VoiceTarget;
import egovframework.unstructured.collector.common.sync.FileArrivalWatcher;
import egovframework.unstructured.collector.common.util.SilentWav;
import egovframework.unstructured.collector.voice.source.BoramiSourceClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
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
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * 접견 동기화 폴더 방식 전 구간(2-3 · 계획서 3.3 통합) — H2 + 임시 폴더에 <b>미리 놓은 파일</b>로 배치를 돌린다.
 *
 * <p>정상 · 누락 · 모호가 T4 성공 · 실패 건수와 사유로 남는지, 실패 건의 동기화 파일이 남는지(재처리가 다시 읽게),
 * 재처리(같은 실행 ID)가 늦게 온 파일을 처리하는지, 폴더를 못 읽으면 접견만 기다리지 않고 실패하고 전화는 도는지,
 * 이 경로에서 브로커 · 요청 전 잔재 삭제가 한 번도 불리지 않는지 본다.</p>
 */
@SpringBootTest
@ActiveProfiles("local")
class VoiceSyncedFolderE2ETest {

    @TempDir
    static Path tmp;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registry.add("voice.source.mode", () -> "MOCK");
        registry.add("voice.broker.mode", () -> "MOCK");
        registry.add("log-collector.enabled", () -> "false");
        registry.add("voice.dirs.base-dir", () -> tmp.toString());
        registry.add("voice.dirs.receive-meet", () -> tmp.resolve("esb/meet").toString());
        registry.add("voice.dirs.receive-phone", () -> tmp.resolve("raw/phone").toString());
        registry.add("voice.dirs.work", () -> tmp.resolve("work").toString());
        registry.add("voice.dirs.xvarm-original", () -> tmp.resolve("xvarm_original").toString());
        registry.add("voice.sync.wait-timeout-sec", () -> "15");
        registry.add("voice.sync.stable-check-ms", () -> "50");
        // 동기화 폴더 방식 · XVARM 조인 없음(2-8 목표 설정) · 예산 0 = 한 번 보고 끝(시험이 30분을 기다리지 않게)
        registry.add("voice.acquire.mode", () -> "SYNCED");
        registry.add("voice.source.xvarm-join", () -> "NONE");
        registry.add("voice.inbound.reconcile.budget-min", () -> "0");
        // 파일은 시험이 직접 놓고 뺀다 — 시뮬레이션 생성 뒤 자동 동기화 흉내(SimInboundSync · 2-7)를 끈다
        registry.add("voice.sim.inbound-sync-auto", () -> "false");
        // 놓는 파일이 평문 무음 WAV 라 복호화를 건너뛴다
        registry.add("voice.decrypt.mode", () -> "SKIP");
    }

    @Autowired
    private VoiceCollectService service;
    @Autowired
    private IdempotencyGuard idempotency;
    @Autowired
    private egovframework.unstructured.collector.voice.source.SimulationDataService sim;
    @Autowired
    private BoramiSourceClient source;
    @Autowired
    private VoiceProperties props;
    @Autowired
    private VoiceDirState dirs;
    @Autowired
    private SourceFileAcquirer acquirer;
    @MockitoSpyBean
    private MockXvarmBrokerClient mockBroker;
    @MockitoSpyBean
    private FileArrivalWatcher watcher;
    @Autowired
    private egovframework.unstructured.collector.voice.controller.VoiceBatchController controller;
    @Autowired
    private egovframework.unstructured.collector.common.health.HealthProbeService health;

    private Path meetDir;
    private Path today;

    private BatchWindow wideWindow() {
        LocalDateTime now = LocalDateTime.now();
        return BatchWindow.manual(now.minusDays(2), now.plusDays(1));
    }

    @BeforeEach
    void setUp() throws IOException {
        sim.seed();
        idempotency.clearAll();
        meetDir = Path.of(dirs.receiveMeet());
        for (Path dir : List.of(meetDir, Path.of(dirs.sortedMeet()))) {   // 수신 폴더 · 후처리 정리 폴더
            if (Files.isDirectory(dir)) {
                try (Stream<Path> s = Files.walk(dir)) {
                    for (Path p : s.sorted(Comparator.reverseOrder()).toList()) {
                        if (!p.equals(dir)) {
                            Files.delete(p);
                        }
                    }
                }
            }
        }
        today = Files.createDirectories(meetDir.resolve(
                LocalDate.now(ZoneId.of("Asia/Seoul")).format(DateTimeFormatter.BASIC_ISO_DATE)));
        clearInvocations(mockBroker, watcher);
    }

    /** 시뮬레이션 접견 대상 — 교정번호 · 녹취 키 순(놓는 자리를 정하려고). */
    private List<VoiceTarget> meetTargets() {
        List<VoiceTarget> ts = source.findMeetTargets(wideWindow(), props.batch().speclMngSeCd(), 100).stream()
                // 시험 실행이 집는 것과 같게 — 대시보드 더미(DMY)는 뺀다(VoiceCollectService.scopeForRun)
                .filter(t -> !egovframework.unstructured.collector.mock.DummyTarget.DASHBOARD.ownsKey(t.idempotencyKey()))
                .sorted(Comparator.comparing(VoiceTarget::idempotencyKey)).toList();
        assertThat(ts).as("시뮬레이션 접견 7건").hasSize(7);
        assertThat(ts.stream().map(VoiceTarget::docId).collect(Collectors.toSet())).as("DOC_ID 가 건마다 다르다").hasSize(7);
        return ts;
    }

    private Path place(VoiceTarget t, String ext) throws IOException {
        Path p = today.resolve(t.docId() + "." + ext);
        Files.write(p, SilentWav.of(1));
        return p;
    }

    private static FileProcOutcome outcomeOf(VoiceBatchResult r, VoiceTarget t) {
        return r.outcomes().stream().filter(o -> o.target().idempotencyKey().equals(t.idempotencyKey()))
                .findFirst().orElseThrow();
    }

    @Test
    @DisplayName("정상 5 · 누락 1 · 모호 1 → 성공 5 · COLLECT 실패 2(사유) · 성공 건 파일은 배치 끝에 지우고 실패 건 파일은 남긴다 · 브로커 · 잔재 삭제 0회")
    void normalMissingAmbiguous() throws IOException {
        assertThat(acquirer).isInstanceOf(SyncedFolderAcquirer.class);
        List<VoiceTarget> ts = meetTargets();
        List<Path> ok = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            ok.add(place(ts.get(i), "wav"));
        }
        Path amb1 = place(ts.get(6), "wav");
        Path amb2 = place(ts.get(6), "mp3");

        VoiceBatchResult r = service.run(wideWindow(), List.of(VoiceKind.MEET), "TEST", true);

        assertThat(r.targetCnt()).isEqualTo(7);
        assertThat(r.successCnt()).as("실패: %s", r.outcomes()).isEqualTo(5);
        assertThat(r.failCnt()).isEqualTo(2);
        FileProcOutcome missing = outcomeOf(r, ts.get(5));
        assertThat(missing.failedAt(FileProcOutcome.STEP_COLLECT)).isTrue();
        assertThat(missing.errMsg()).contains("동기화 폴더에 파일이 없다 — " + ts.get(5).docId() + ".* · 한 번 확인 · 기다리지 않음");
        FileProcOutcome ambiguous = outcomeOf(r, ts.get(6));
        assertThat(ambiguous.failedAt(FileProcOutcome.STEP_COLLECT)).isTrue();
        assertThat(ambiguous.errMsg()).contains("같은 이름의 파일이 둘 이상이다");
        assertThat(amb1).as("실패 건의 동기화 파일은 남긴다 — 재처리가 다시 읽는다").exists();
        assertThat(amb2).exists();
        assertThat(ok).as("성공 건의 동기화 파일은 배치 끝(전송 마감 뒤)에 지운다")
                .allSatisfy(p -> assertThat(p).doesNotExist());
        verify(mockBroker, never()).extract(any(), any());
        verify(mockBroker, never()).extract(any());
        verify(watcher, never()).clearStale(any(VoiceTarget.class));
    }

    @Test
    @DisplayName("생산자-소비자(확보 2 · STT 2)도 같은 대조 결과를 쓴다")
    void pipelinedUsesSameReconcile() throws IOException {
        List<VoiceTarget> ts = meetTargets();
        for (int i = 0; i < 6; i++) {
            place(ts.get(i), "wav");
        }

        VoiceBatchResult r = service.run(wideWindow(), List.of(VoiceKind.MEET), "TEST", true, ResumeMode.FULL, null,
                new Workers(2, 2));

        assertThat(r.successCnt()).as("실패: %s", r.outcomes()).isEqualTo(6);
        assertThat(outcomeOf(r, ts.get(6)).errMsg()).contains("동기화 폴더에 파일이 없다 — " + ts.get(6).docId() + ".*");
    }

    @Test
    @DisplayName("재처리(같은 실행 ID) — 늦게 온 파일을 처리하고, 앞서 성공한 건은 '이미 처리된 건' 으로 건너뛴다 · 둘 다 파일을 치운다")
    void reopenPicksUpLateFile() throws IOException {
        List<VoiceTarget> ts = meetTargets();
        List<Path> firstPlaced = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            firstPlaced.add(place(ts.get(i), "wav"));
        }
        VoiceBatchResult first = service.run(wideWindow(), List.of(VoiceKind.MEET), "TEST", true);
        assertThat(first.failCnt()).isEqualTo(1);
        assertThat(firstPlaced).allSatisfy(p -> assertThat(p).doesNotExist());
        Path resent = place(ts.get(0), "wav");   // 보라미가 처리 끝난 녹음을 다시 넣었다
        Path late = place(ts.get(6), "m4a");

        VoiceBatchResult again = service.run(wideWindow(), List.of(VoiceKind.MEET), "TEST", true, ResumeMode.FULL,
                first.execId(), Workers.sequential(), null,
                new VoiceCollectService.Reopened(first.execId(), Set.of(ts.get(6).idempotencyKey()),
                        ts.stream().map(VoiceTarget::idempotencyKey).collect(Collectors.toSet())));

        assertThat(again.execId()).isEqualTo(first.execId());
        assertThat(outcomeOf(again, ts.get(6)).status()).as("실패: %s", again.outcomes()).isEqualTo(ProcStatus.SUCCESS);
        assertThat(again.outcomes()).filteredOn(o -> o.status() == ProcStatus.SKIPPED).hasSize(6);
        assertThat(late).as("늦게 와 이번에 성공 — 지운다").doesNotExist();
        assertThat(resent).as("'이미 처리된 건' 에 다시 온 파일도 치운다").doesNotExist();
    }

    @Test
    @DisplayName("상태 · 헬스 · 흐름 설명(2-6) — 동기화 폴더 칸은 이름 없이 · '동기화 폴더' 배지 · 접견 단계는 '3단 조회 → 동기화 폴더 대조'")
    @SuppressWarnings("unchecked")
    void statusHealthAndTrack() throws IOException {
        List<VoiceTarget> ts = meetTargets();
        place(ts.get(0), "wav");

        Map<String, Object> st = controller.status();

        Map<String, Object> inbound = (Map<String, Object>) st.get("inbound");
        assertThat(inbound.get("used")).isEqualTo(true);
        assertThat((String) inbound.get("mode")).startsWith("SYNCED");
        assertThat(((Map<String, Object>) st.get("modes")).get("acquire")).isEqualTo(inbound.get("mode"));
        Map<String, Object> meet = (Map<String, Object>) inbound.get("meet");
        assertThat(meet.get("readable")).isEqualTo(true);
        assertThat(meet.get("files")).isEqualTo(1);
        assertThat(meet.get("latestDateDir")).isEqualTo(today.getFileName().toString());
        assertThat(((Map<String, Object>) inbound.get("photo")).get("readable")).isEqualTo(true);
        assertThat(inbound.toString()).as("파일 이름(DOC_ID)은 내보내지 않는다").doesNotContain(ts.get(0).docId());
        Map<String, Object> track = (Map<String, Object>) ((Map<String, Object>) st.get("tracks")).get("meet");
        assertThat((String) track.get("desc")).contains("3단 조회").contains("동기화 폴더");
        assertThat((List<Map<String, Object>>) track.get("steps")).extracting(s -> s.get("label"))
                .contains("동기화 폴더 대조").doesNotContain("XVARM 브로커", "ESB 수신");
        assertThat((List<String>) st.get("warnings")).noneMatch(w -> w.contains("동기화 폴더를 읽을 수 없다"));

        Map<String, Object> h = health.health(true);
        assertThat((List<Map<String, Object>>) h.get("items")).anySatisfy(it -> {
            assertThat(it.get("key")).isEqualTo("inbound");
            assertThat(it.get("label")).isEqualTo("동기화 폴더");
            assertThat(it.get("state")).isEqualTo("UP");
            assertThat(String.valueOf(it.get("detail"))).contains("접견 파일 1개").doesNotContain(ts.get(0).docId());
        }).noneSatisfy(it -> assertThat(it.get("key")).isEqualTo("broker"));
    }

    @Test
    @DisplayName("접견 동기화 폴더를 못 읽으면 기다리지 않고 접견만 COLLECT 실패 — 전화는 그대로 돈다 · 상태 경고 · 배지 빨강")
    @SuppressWarnings("unchecked")
    void unreadableFolderFailsMeetOnly() throws IOException {
        meetTargets();
        Files.delete(today);
        Files.delete(meetDir);
        try {
            assertThat((List<String>) controller.status().get("warnings"))
                    .anyMatch(w -> w.contains("동기화 폴더를 읽을 수 없다") && w.contains("폴더가 없다"));
            assertThat((List<Map<String, Object>>) health.health(true).get("items"))
                    .anySatisfy(it -> {
                        assertThat(it.get("key")).isEqualTo("inbound");
                        assertThat(it.get("state")).isEqualTo("DOWN");
                    });

            VoiceBatchResult r = service.run(wideWindow(), null, "TEST", true);

            assertThat(r.outcomes()).filteredOn(o -> o.target().kind() == VoiceKind.MEET)
                    .hasSize(7)
                    .allSatisfy(o -> {
                        assertThat(o.failedAt(FileProcOutcome.STEP_COLLECT)).isTrue();
                        assertThat(o.errMsg()).contains("동기화 폴더를 읽을 수 없다").contains("폴더가 없다");
                    });
            assertThat(r.outcomes()).filteredOn(o -> o.target().kind() == VoiceKind.PHONE)
                    .hasSize(7).allSatisfy(o -> assertThat(o.isSuccess()).as("전화: %s", o.errMsg()).isTrue());
        } finally {
            Files.createDirectories(meetDir);
        }
    }
}
