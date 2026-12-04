package egovframework.unstructured.collector.batch;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import egovframework.unstructured.collector.common.config.VoiceProperties;
import egovframework.unstructured.collector.common.logging.LogCollectorClient;
import egovframework.unstructured.collector.common.model.BatchWindow;
import egovframework.unstructured.collector.image.batch.ImageCollectService;
import egovframework.unstructured.collector.voice.batch.ResumeMode;
import egovframework.unstructured.collector.voice.batch.VoiceBatchResult;
import egovframework.unstructured.collector.voice.batch.VoiceCollectService;
import egovframework.unstructured.collector.voice.batch.Workers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 긴급 재처리 체인(2026-10-06) — 음성: 누른 배치까지 이전 실패를 오래된 순으로 같은 실행 ID 로 다시 열어 · 이미지: 실패 이미지 배치 전부 ·
 * 중간 실패해도 계속 · 체인을 못 쓰면 예전처럼 새 실행 ID.
 */
class UnstructuredReprocessChainTest {

    private static final ObjectMapper OM = new ObjectMapper();
    private static final LocalDateTime D15 = LocalDateTime.of(2026, 10, 15, 0, 0);

    private VoiceCollectService voice;
    private ImageCollectService image;
    private LogCollectorClient logc;
    private UnstructuredBatchService service;

    @BeforeEach
    void setUp() {
        voice = mock(VoiceCollectService.class);
        image = mock(ImageCollectService.class);
        logc = mock(LogCollectorClient.class);
        VoiceProperties.Batch batch = mock(VoiceProperties.Batch.class);
        when(batch.jobId()).thenReturn("VOICE_ANALYSIS");
        when(batch.testJobId()).thenReturn("TEST_BATCH");
        when(batch.periodicLagMin()).thenReturn(20);
        VoiceProperties vp = mock(VoiceProperties.class);
        when(vp.batch()).thenReturn(batch);
        when(logc.isEnabled()).thenReturn(true);
        when(logc.reopenBatch(anyString(), any(), any(), any())).thenReturn(true);
        when(logc.reopenBatch(anyString(), any(), any(), any(), any())).thenReturn(true);
        // 다시 연 배치는 자기 T4 건만 처리한다 — 기본은 T4 비어 있음(구간 전체)
        try {
            when(logc.fileProcs(anyString(), org.mockito.ArgumentMatchers.anyInt())).thenReturn(OM.readTree("{\"rows\":[]}"));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        // 체인은 보내기 직전에 배치 상태를 다시 본다(전송 대기 · 실행 중이면 건너뜀) — 기본은 실패 배치 · 전송 단계 없음
        when(logc.batchDetail(anyString())).thenAnswer(inv -> OM.readTree(
                "{\"batch\":{\"exec_id\":\"" + inv.getArgument(0) + "\",\"exec_sts_cd\":\"FAIL\"},\"steps\":[]}"));
        when(voice.defaultWorkers()).thenReturn(Workers.sequential());
        when(voice.run(any(), any(), any(), anyBoolean(), any(), any(), any(), any(), any()))
                .thenAnswer(inv -> result(((VoiceCollectService.Reopened) inv.getArgument(8)).execId()));
        service = new UnstructuredBatchService(voice, image, vp, logc, new UnstructuredBatchProperties(
                new UnstructuredBatchProperties.Admin("", Duration.ofSeconds(2), Duration.ofSeconds(3)),
                new UnstructuredBatchProperties.Schedule(300000, "Asia/Seoul"),
                new UnstructuredBatchProperties.Batch(true, 1500)),
                mock(egovframework.unstructured.collector.common.transfer.TransmitHoldClient.class),
                egovframework.unstructured.collector.common.config.TestRunGuard.allowAll());
        ReflectionTestUtils.setField(service, "catchupLookbackDays", 30);
    }

    private static VoiceBatchResult result(String execId) {
        return new VoiceBatchResult(execId, true, "w", 3, 3, 0, 0, 10L, Map.of(), List.of(), List.of());
    }

    private static LogCollectorClient.ChainBatch voiceBatch(String id, int day) {
        return new LogCollectorClient.ChainBatch(id, "FAIL", "VOICE_ANALYSIS", "음성", D15.plusDays(day).plusHours(2),
                D15.plusDays(day - 1), D15.plusDays(day));
    }

    private JsonNode t4(String... failedRecs) throws Exception {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (String r : failedRecs) {
            rows.add(Map.of("rec_file_id", r, "inmate_pid", "P-" + r, "file_nm", r + ".m4a", "proc_sts_cd", "FAIL"));
        }
        rows.add(Map.of("rec_file_id", "OK", "inmate_pid", "P-OK", "proc_sts_cd", "SUCCESS"));
        return OM.valueToTree(Map.of("rows", rows));
    }

    private UnstructuredBatchService.Plan voicePlan(String origin, ResumeMode mode) {
        return new UnstructuredBatchService.Plan(BatchWindow.manual(D15, D15.plusDays(1)), mode, origin, false,
                "ADMIN/reprocess:" + origin, false);
    }

    @Test
    @DisplayName("음성 17 클릭 — 15 → 16 → 17 을 같은 실행 ID 로 다시 열어 각자 구간으로 · 17 은 요청 단계, 앞 배치는 전송부터 · 원래 실패 키를 넘긴다")
    @SuppressWarnings("unchecked")
    void voiceChainOldestFirstSameIds() throws Exception {
        when(logc.pendingChain("UNS17")).thenReturn(List.of(voiceBatch("UNS15", 0), voiceBatch("UNS16", 1), voiceBatch("UNS17", 2)));
        when(logc.fileProcs(anyString(), anyInt())).thenAnswer(inv -> t4("K-" + inv.getArgument(0)));
        BiConsumer<String, Boolean> onExecId = mock(BiConsumer.class);

        String sum = service.execute(voicePlan("UNS17", ResumeMode.FROM_ANALYZE), onExecId);

        verify(onExecId).accept("UNS17", true);
        InOrder o = inOrder(logc, voice);
        for (String id : List.of("UNS15", "UNS16", "UNS17")) {
            // 앞 배치(UNS15·16)는 FROM_SEND → DEIDENT 부터, 원배치(UNS17)는 요청 단계 FROM_ANALYZE → ANALYZE 부터.
            // 어느 쪽이든 수집(COLLECT)은 지우지 않는다 — 그게 D17 수정의 핵심이다.
            o.verify(logc).reopenBatch(eq(id), eq("ADMIN/reprocess:UNS17"), any(), any(),
                    eq(id.equals("UNS17") ? "ANALYZE" : "DEIDENT"));
            ArgumentCaptor<BatchWindow> w = ArgumentCaptor.forClass(BatchWindow.class);
            ArgumentCaptor<ResumeMode> mode = ArgumentCaptor.forClass(ResumeMode.class);
            ArgumentCaptor<VoiceCollectService.Reopened> re = ArgumentCaptor.forClass(VoiceCollectService.Reopened.class);
            o.verify(voice).run(w.capture(), isNull(), eq("ADMIN/reprocess:UNS17"), eq(false), mode.capture(), eq(id), any(), isNull(),
                    re.capture());
            assertThat(re.getValue().execId()).isEqualTo(id);
            assertThat(re.getValue().failedKeys()).containsExactly("K-" + id);   // 성공 행은 넘기지 않는다
            assertThat(re.getValue().ownKeys()).as("자기 T4 건 전부 — 구간 조회를 이 건들로 좁힌다").containsExactlyInAnyOrder("K-" + id, "OK");
            assertThat(mode.getValue()).isEqualTo(id.equals("UNS17") ? ResumeMode.FROM_ANALYZE : ResumeMode.FROM_SEND);
        }
        verify(voice, never()).run(any(), any(), any(), anyBoolean(), any(), any(), any(), any());   // 새 실행 ID 경로는 안 탄다
        assertThat(sum).contains("체인(음성) 3건").contains("UNS15").contains("UNS17");
    }

    @Test
    @DisplayName("다시 연 배치의 T4 를 못 읽으면 다시 돌지 않는다 — 자기 건을 모르면 구간 전체를 훑어 다른 배치 건을 가져갈 수 있다")
    void noReopenWithoutT4() {
        when(logc.pendingChain("UNS17")).thenReturn(List.of(voiceBatch("UNS17", 2)));
        when(logc.fileProcs(anyString(), anyInt())).thenReturn(null);

        String sum = service.execute(voicePlan("UNS17", ResumeMode.FROM_SEND), null);

        assertThat(sum).contains("UNS17 T4 확인 실패 — 다시 돌지 않음");
        verify(logc, never()).reopenBatch(anyString(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("자기 건의 원본이 없으면 다시 열지 않는다 — 열어 봤자 못 하면서 T1 실행일시만 덮는다")
    void noReopenWhenSourceGone() {
        // 2026-10-16 개발계: 10-03 · 10-05 옛 더미 7건이 이랬다. 원본(DMY-…)이 보존 기간을 넘겨 지워져
        //   구간 조회 27건 중 자기 건이 0건이었는데, 다시 열기가 먼저라 T1 의 실행일시 · 완료일시 ·
        //   TRIGGER_BY 가 지금 값으로 덮였다. 화면에는 '방금 0초 실행' 인데 실패 건수는 그대로 —
        //   [긴급 재처리]를 눌러도 아무 일도 안 일어나는 것처럼 보였다.
        when(logc.pendingChain("UNS17")).thenReturn(List.of(voiceBatch("UNS17", 2)));
        when(logc.fileProcs(anyString(), anyInt())).thenAnswer(inv -> t4("K-" + inv.getArgument(0)));
        when(voice.noReopenTargets(any(), any(), anyBoolean())).thenReturn(true);

        String sum = service.execute(voicePlan("UNS17", ResumeMode.FROM_SEND), null);

        assertThat(sum).contains("건너뜀(원본 없음 — 재처리로 해소 불가");
        verify(logc, never()).reopenBatch(anyString(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("중간 배치가 실패해도 다음 배치로 계속 — 실패한 배치만 FAIL 로 닫는다 · 다시 열기 실패는 건너뛴다")
    void continuesAfterFailure() {
        when(logc.pendingChain("UNS17")).thenReturn(List.of(voiceBatch("UNS15", 0), voiceBatch("UNS16", 1), voiceBatch("UNS17", 2)));
        when(logc.reopenBatch(eq("UNS15"), any(), any(), any(), any())).thenReturn(false);
        org.mockito.Mockito.doThrow(new IllegalStateException("acquire down"))
                .when(voice).run(any(), any(), any(), anyBoolean(), any(), eq("UNS16"), any(), any(), any());

        String sum = service.execute(voicePlan("UNS17", ResumeMode.FROM_SEND), null);

        verify(voice, never()).run(any(), any(), any(), anyBoolean(), any(), eq("UNS15"), any(), any(), any());
        verify(logc).finishBatch(eq("UNS16"), eq("FAIL"), anyInt(), isNull(), isNull(), isNull(), anyString());
        verify(voice).run(any(), any(), any(), anyBoolean(), any(), eq("UNS17"), any(), any(), any());
        assertThat(sum).contains("UNS15 다시 열기 실패").contains("UNS16 실패").contains("UNS17 음성");
    }

    @Test
    @DisplayName("이미지 — 실패 이미지 배치 전부(all=true)를 오래된 순으로 다시 열어 · 원배치 T4 실패 행을 넘긴다")
    @SuppressWarnings("unchecked")
    void imageAllFailedBatches() throws Exception {
        when(logc.failedChain("IMG15", true)).thenReturn(List.of(
                new LogCollectorClient.ChainBatch("IMG15", "PARTIAL", "IMAGE_COLLECT", "수용자 이미지 수집", D15, null, null),
                new LogCollectorClient.ChainBatch("IMG17", "FAIL", "IMAGE_COLLECT", "수용자 이미지 수집", D15.plusDays(2), null, null)));
        when(logc.fileProcs(anyString(), anyInt())).thenAnswer(inv -> t4("F-" + inv.getArgument(0)));
        when(image.runReopened(any(), anyString(), any(), any())).thenReturn(mock(ImageCollectService.ImageRunResult.class));
        UnstructuredBatchService.Plan p = new UnstructuredBatchService.Plan(BatchWindow.manual(D15, D15.plusSeconds(1)),
                ResumeMode.FULL, "IMG15", false, "ADMIN/reprocess:IMG15", false, true);

        service.execute(p, null);

        InOrder o = inOrder(logc, image);
        for (String id : List.of("IMG15", "IMG17")) {
            o.verify(logc).reopenBatch(eq(id), any(), isNull(), isNull());
            ArgumentCaptor<List<JsonNode>> rows = ArgumentCaptor.forClass(List.class);
            // T1 구간이 없던 배치(창을 남기기 전) — 창 없이 전원을 다시 본다
            o.verify(image).runReopened(any(), eq(id), rows.capture(), isNull());
            assertThat(rows.getValue()).extracting(n -> n.path("rec_file_id").asText()).containsExactly("F-" + id);
        }
        verify(image, never()).run(any(), any());
    }

    @Test
    @DisplayName("이미지 — 원배치 T1 구간이 있으면 그 창으로 다시 조회한다(1201 수집쿼리) · 구간이 없던 옛 배치는 창 없이")
    void imageReopenUsesOriginWindow() throws Exception {
        when(logc.failedChain("IMG15", true)).thenReturn(List.of(
                new LogCollectorClient.ChainBatch("IMG15", "FAIL", "IMAGE_COLLECT", "수용자 이미지 수집", D15.plusHours(3),
                        D15.minusDays(1), D15),
                new LogCollectorClient.ChainBatch("IMG17", "FAIL", "IMAGE_COLLECT", "수용자 이미지 수집", D15.plusDays(2), null, null)));
        when(logc.fileProcs(anyString(), anyInt())).thenAnswer(inv -> t4("F-" + inv.getArgument(0)));
        when(image.runReopened(any(), anyString(), any(), any())).thenReturn(mock(ImageCollectService.ImageRunResult.class));
        UnstructuredBatchService.Plan p = new UnstructuredBatchService.Plan(BatchWindow.manual(D15, D15.plusSeconds(1)),
                ResumeMode.FULL, "IMG15", false, "ADMIN/reprocess:IMG15", false, true);

        service.execute(p, null);

        verify(logc).reopenBatch(eq("IMG15"), any(), eq(D15.minusDays(1)), eq(D15));
        verify(image).runReopened(any(), eq("IMG15"), any(), eq(BatchWindow.manual(D15.minusDays(1), D15)));
        verify(image).runReopened(any(), eq("IMG17"), any(), isNull());
    }

    @Test
    @DisplayName("체인을 못 쓰면(호출 실패 null · 그새 처리돼 빈 목록) 재처리하지 않는다 — 새 실행 ID 로 원배치 구간을 돌지 않는다(2026-10-16)")
    void noFallbackWithoutChain() {
        for (List<LogCollectorClient.ChainBatch> none : java.util.Arrays.<List<LogCollectorClient.ChainBatch>>asList(null, List.of())) {
            when(logc.pendingChain("UNS17")).thenReturn(none);

            String summary = service.execute(voicePlan("UNS17", ResumeMode.FROM_SEND), null);

            assertThat(summary).contains("재처리 안 함").contains("새 실행 ID 로 돌지 않는다");
        }
        verify(voice, never()).run(any(), any(), any(), anyBoolean(), any(), any(), any(), any());
        verify(voice, never()).run(any(), any(), any(), anyBoolean(), any(), any(), any(), any(), any());
        verify(image, never()).run(any(), any());
        verify(logc, never()).reopenBatch(anyString(), any(), any(), any(), any());
    }
}
