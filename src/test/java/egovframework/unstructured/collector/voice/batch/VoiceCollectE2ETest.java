package egovframework.unstructured.collector.voice.batch;

import egovframework.unstructured.collector.common.inbound.InboundKind;
import egovframework.unstructured.collector.common.model.BatchWindow;
import egovframework.unstructured.collector.common.model.FileProcOutcome;
import egovframework.unstructured.collector.common.model.ProcStatus;
import egovframework.unstructured.collector.common.model.VoiceKind;
import egovframework.unstructured.collector.fixture.TestTarget;
import egovframework.unstructured.collector.fixture.TestInboundSync;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 전 구간 테스트 E2E — <b>Phase 1 의 완료 판정 기준</b>이다.
 *
 * <p>보라미도 NPU 도 없는 상태에서 배치가 끝까지 도는지 본다.
 * 대상 선별 → 파일 확보 → 복호화(통과) → STT → 처리 이력까지의 배선이 전부 이어져 있어야 통과한다.</p>
 *
 * <p>여기서 검증할 것은 <b>우리 쪽 파이프라인이 완성됐는가</b>이다 — 이 서비스는 STT 까지가 범위이고
 * 텍스트를 외부로 보내지 않는다.</p>
 */
@SpringBootTest
@ActiveProfiles("local")
class VoiceCollectE2ETest {

    @TempDir
    static Path tmp;

    @DynamicPropertySource
    static void dirs(DynamicPropertyRegistry registry) {
        // local 프로파일 기본 조회는 DIRECT_JDBC 다 — 시험 화면용 기본값이다.
        // 이 테스트는 외부 의존 없이 도는 전 구간 테스트가 전제이므로 조회 스위치를 테스트 으로 고정한다.
        registry.add("voice.source.mode", () -> "DIRECT_JDBC");
        registry.add("voice.source.direct-db.url", () -> egovframework.unstructured.collector.common.config.BoramiTestDb.URL);
        registry.add("voice.source.direct-db.username", () -> egovframework.unstructured.collector.common.config.BoramiTestDb.USER);
        // 테스트가 ./work 를 오염시키지 않게 임시 디렉터리로 돌린다.
        // 로그 컬렉터를 끈다 — 테스트는 외부 프로세스에 기대면 안 된다.
        // local 프로파일 기본은 enabled=true + localhost:8090 이라, 그 포트에서 무언가 듣고 있지만
        // 응답하지 않으면 호출마다 30초씩 멈춰 빌드가 통째로 늘어진다(실제로 그렇게 늘어졌다).
        registry.add("log-collector.enabled", () -> "false");
        registry.add("voice.dirs.base-dir", () -> tmp.toString());
        registry.add("voice.dirs.receive-meet", () -> tmp.resolve("raw/meet").toString());
        registry.add("voice.dirs.receive-phone", () -> tmp.resolve("raw/phone").toString());
        registry.add("voice.dirs.work", () -> tmp.resolve("work").toString());
        registry.add("test.seed-original-dir", () -> tmp.resolve("seed_original").toString());
        registry.add("voice.sync.wait-timeout-sec", () -> "15");
        registry.add("voice.sync.stable-check-ms", () -> "50");
    }

    @Autowired
    private VoiceCollectService service;
    @Autowired
    private egovframework.unstructured.collector.common.transfer.AgentConnectorClient connector;

    @Autowired
    private IdempotencyGuard idempotency;

    @Autowired
    private egovframework.unstructured.collector.voice.source.TestDataSeeder seeder;

    @Autowired
    private TestInboundSync inboundSync;

    /** 보라미 동기화 흉내로 FXT 접견 파일을 다시 넣는다 — 성공 건 파일은 배치 끝에 지운다. */
    private void placeMeets() {
        inboundSync.sync(new TestInboundSync.Request(Set.of(InboundKind.MEET), null, null, null, null, TestTarget.SEEDER, null), "TEST");
    }

    private BatchWindow wideWindow() {
        LocalDateTime now = LocalDateTime.now();
        return BatchWindow.manual(now.minusDays(2), now.plusDays(1));
    }

    @BeforeEach
    void resetIdempotency() {
        idempotency.clearAll();   // 시딩보다 먼저 — 시딩 직후 보라미 동기화 흉내는 처리 표식이 남은 접견을 넣지 않는다
        seeder.seed();              // H2 를 시험 기본 10건으로
    }

    @Test
    @DisplayName("테스트 전 구간이 이어져 배치가 끝까지 돈다")
    void runsEndToEnd() {
        VoiceBatchResult result = service.run(wideWindow(), null, "TEST", true);

        // 넓은 창 = 일배치용(접견 5·전화 5, 어제) + 주기배치용(접견 2·전화 2, 최근 10분) = 14
        assertThat(result.targetCnt()).as("시험 데이터 대상 접견 7 + 전화 7").isEqualTo(14);
        assertThat(result.failCnt()).as("실패 없이 전부 처리돼야 한다").isZero();
        assertThat(result.successCnt()).isEqualTo(14);
        assertThat(result.execStsCd()).isEqualTo("SUCCESS");
        assertThat(result.execId()).isNotBlank();
    }

    @Test
    @DisplayName("STT 텍스트가 실제로 만들어진다 — 빈 텍스트면 처리한 의미가 없다")
    void producesSttText() {
        VoiceBatchResult result = service.run(wideWindow(), List.of(VoiceKind.PHONE), "TEST", true);

        assertThat(result.outcomes()).isNotEmpty();
        assertThat(result.outcomes())
                .filteredOn(FileProcOutcome::isSuccess)
                .allSatisfy(o -> assertThat(o.sttChars()).isPositive());
    }

    @Test
    @DisplayName("STT 결과는 에이전트 커넥터(bypass → 제논)로 보낸다 — 건마다 수신증 하나, PV 에는 결과 폴더(xenon)가 생기지 않는다")
    void sendsSttResultsToAgentConnector() throws Exception {
        VoiceBatchResult result = service.run(wideWindow(), null, "TEST", true);

        assertThat(result.transfer()).containsEntry("mode", "REST").containsEntry("sent", String.valueOf(result.successCnt()));
        List<egovframework.unstructured.collector.common.transfer.AgentConnectorClient.Receipt> receipts = connector.receipts(result.execId());
        assertThat(receipts).hasSize(result.successCnt());
        for (FileProcOutcome o : result.outcomes()) {
            assertThat(o.sttPath()).startsWith("agent-connector:").endsWith(".json");
            var r = receipts.stream().filter(x -> o.target().idempotencyKey().equals(x.metadata().get("idempotency_key")))
                    .findFirst().orElseThrow();
            assertThat(r.code()).isEqualTo("SUCCESS");
            assertThat(r.type()).isEqualTo("VOICE");
            assertThat(r.inmateNo()).isEqualTo(o.target().corrNo());
            assertThat(r.metadata()).containsEntry("exec_id", result.execId()).containsEntry("kind", o.target().kind().name());
        }
        assertThat(tmp.resolve("xenon")).as("결과를 PV 에 남기지 않는다").doesNotExist();
    }

    @Test
    @DisplayName("T2 단계 요약 — 4단계(COLLECT · ANALYZE · DEIDENT · SEND) 네 행, 전부 성공")
    void recordsCollectAndAnalyzeSteps() {
        VoiceBatchResult result = service.run(wideWindow(), null, "TEST", true);

        // SEND 는 에이전트 커넥터 전송 구간이다 — 여기까지 남아야 파이프라인 로그가 ANALYZE 에서 끊기지 않는다.
        assertThat(result.steps()).extracting(VoiceBatchResult.StepLog::stepTypeCd)
                .containsExactly("COLLECT", "ANALYZE", "DEIDENT", "SEND");
        assertThat(result.steps()).allSatisfy(st -> {
            assertThat(st.stepStsCd()).isEqualTo("SUCCESS");
            assertThat(st.inCnt()).isEqualTo(14);
            assertThat(st.outCnt()).isEqualTo(14);
            assertThat(st.errCnt()).isZero();
        });
    }

    @Test
    @DisplayName("보라미가 이미 가진 STT 는 오디오를 거치지 않고 재사용한다(Q1 시나리오)")
    void reusesSourceSttWhenAvailable() {
        VoiceBatchResult result = service.run(wideWindow(), List.of(VoiceKind.PHONE), "TEST", true);

        // 전화 7건(일배치 5 + 주기 2) 중 1건이 기존 STT 보유 시나리오다. 그 건도 성공해야 한다.
        assertThat(result.successCnt()).isEqualTo(7);
        assertThat(result.failCnt()).isZero();
    }

    @Test
    @DisplayName("두 번 돌려도 같은 건을 다시 처리하지 않는다 — 주기배치 창이 겹치기 때문")
    void isIdempotentAcrossRuns() {
        VoiceBatchResult first = service.run(wideWindow(), null, "TEST", true);
        assertThat(first.successCnt()).isEqualTo(14);

        VoiceBatchResult second = service.run(wideWindow(), null, "TEST", true);

        assertThat(second.skippedCnt()).as("두 번째 실행은 전부 건너뛴다").isEqualTo(14);
        assertThat(second.successCnt()).isZero();
        assertThat(second.outcomes())
                .allSatisfy(o -> assertThat(o.status()).isEqualTo(ProcStatus.SKIPPED));
    }

    @Test
    @DisplayName("멱등 표식을 지우면 다시 처리할 수 있다 — 재처리용")
    void canReprocessAfterClearing() {
        service.run(wideWindow(), null, "TEST", true);
        idempotency.clearAll();
        placeMeets();   // 첫 실행이 성공 건 파일을 지웠다 — 보라미가 다시 넣은 셈

        VoiceBatchResult again = service.run(wideWindow(), null, "TEST", true);

        assertThat(again.successCnt()).isEqualTo(14);
        assertThat(again.skippedCnt()).isZero();
    }

    @Test
    @DisplayName("종류를 지정하면 그것만 처리한다")
    void filtersByKind() {
        VoiceBatchResult meetOnly = service.run(wideWindow(), List.of(VoiceKind.MEET), "TEST", true);

        assertThat(meetOnly.targetCnt()).isEqualTo(7);
        assertThat(meetOnly.outcomes())
                .allSatisfy(o -> assertThat(o.target().kind()).isEqualTo(VoiceKind.MEET));
    }

    @Test
    @DisplayName("시간창별 대상 — 일배치 창은 접견 5·전화 5, 10분 주기 창은 접견 2·전화 2 (총 14건, 10초 안에 끝난다)")
    void testRespectsWindows() {
        LocalDateTime now = LocalDateTime.now();
        long t0 = System.currentTimeMillis();
        VoiceBatchResult daily = service.run(BatchWindow.daily(now), null, "TEST", true);
        VoiceBatchResult periodic = service.run(BatchWindow.periodic(now, 20), null, "TEST", true);
        long elapsed = System.currentTimeMillis() - t0;

        assertThat(daily.targetCnt()).isEqualTo(10);
        assertThat(daily.outcomes()).filteredOn(o -> o.target().kind() == VoiceKind.MEET).hasSize(5);
        assertThat(daily.outcomes()).filteredOn(o -> o.target().kind() == VoiceKind.PHONE).hasSize(5);
        assertThat(periodic.targetCnt()).isEqualTo(4);
        assertThat(periodic.outcomes()).filteredOn(o -> o.target().kind() == VoiceKind.MEET).hasSize(2);
        assertThat(periodic.outcomes()).filteredOn(o -> o.target().kind() == VoiceKind.PHONE).hasSize(2);
        assertThat(daily.successCnt() + periodic.successCnt()).isEqualTo(14);
        assertThat(elapsed).as("시험 기본 12건은 두 배치 합쳐 10초 안에 끝나야 한다").isLessThan(10_000L);
    }

    @Test
    @DisplayName("다시 연 배치는 자기 T4 건만 처리한다 — 구간 안의 다른 배치 건은 손대지 않는다(2026-10-16 E2E 결함) · 자기 건이 없으면 구간 전체")
    void reopenedProcessesOnlyOwnKeys() {
        List<String> keys = service.run(wideWindow(), List.of(VoiceKind.MEET), "TEST", true).outcomes().stream()
                .map(o -> o.target().idempotencyKey()).toList();
        assertThat(keys).hasSize(7);
        idempotency.clearAll();
        placeMeets();   // 첫 실행이 성공 건 파일을 지웠다
        java.util.Set<String> own = java.util.Set.copyOf(keys.subList(0, 3));

        VoiceBatchResult reopened = service.run(wideWindow(), List.of(VoiceKind.MEET), "TEST", true, ResumeMode.FULL, "TST-OWN",
                Workers.sequential(), null, new VoiceCollectService.Reopened("TST-OWN", own, own));

        assertThat(reopened.outcomes()).extracting(o -> o.target().idempotencyKey()).containsExactlyInAnyOrderElementsOf(own);
        assertThat(reopened.successCnt()).isEqualTo(3);
        VoiceBatchResult next = service.run(wideWindow(), List.of(VoiceKind.MEET), "TEST", true);
        assertThat(next.successCnt()).as("다른 배치 몫 4건은 손대지 않아 다음 실행이 처리한다").isEqualTo(4);
        assertThat(next.skippedCnt()).as("다시 연 배치가 처리한 3건만 표식").isEqualTo(3);

        idempotency.clearAll();
        VoiceBatchResult whole = service.run(wideWindow(), List.of(VoiceKind.MEET), "TEST", true, ResumeMode.FULL, "TST-ALL",
                Workers.sequential(), null, new VoiceCollectService.Reopened("TST-ALL", java.util.Set.of()));
        assertThat(whole.targetCnt()).as("자기 건 목록이 없으면 예전처럼 구간 전체").isEqualTo(7);
    }

    @Test
    @DisplayName("SKIPPED 건은 T4 집계에서 빠진다 — 정합성 대사가 어긋나지 않게")
    void skippedNotCountedAsSuccess() {
        service.run(wideWindow(), null, "TEST", true);

        VoiceBatchResult second = service.run(wideWindow(), null, "TEST", true);

        // T1.SUCCESS_CNT == Σ(T3·T4·T5) 규칙상, 건너뛴 건을 성공으로 세면 대사가 깨진다
        assertThat(second.successCnt()).isZero();
        assertThat(second.execStsCd()).isEqualTo("SUCCESS");   // 실패가 없으므로 SUCCESS
    }
}
