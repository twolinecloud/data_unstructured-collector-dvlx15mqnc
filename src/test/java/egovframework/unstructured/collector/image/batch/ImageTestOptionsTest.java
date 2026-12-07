package egovframework.unstructured.collector.image.batch;

import egovframework.unstructured.collector.image.model.ImageStage;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** 운영에서 막는 사진 수집 옵션 — 정기 · 재처리 · 문서 수동 실행(본문 없음)은 통과해야 한다. */
class ImageTestOptionsTest {

    @Test
    @DisplayName("통과 — 본문 없음(문서 H-5 ①) · 통합 배치 · 재처리 체인 값 · 교정번호 지정 · force")
    void operationalRequestsPass() {
        assertThat(ImageCollectService.testOptionsOf(null)).isEmpty();
        assertThat(ImageCollectService.testOptionsOf(req(null, null, null, null, null, null, false, false, null))).isEmpty();
        assertThat(ImageCollectService.testOptionsOf(req(null, null, null, null, false, 0L, false, false, null))).isEmpty();
        assertThat(ImageCollectService.testOptionsOf(req(List.of("2023000001"), null, null, null, true, null, false, false, null)))
                .isEmpty();
        assertThat(ImageCollectService.testOptionsOf(req(null, " ", null, null, null, 0L, null, null, Map.of()))).isEmpty();
    }

    @Test
    @DisplayName("통과 — N차 초기 적재(arrivedOnly) · 샘플 검증(sampleCheck)은 운영 옵션이다")
    void arrivedOnlyAndSampleCheckAreOperational() {
        assertThat(ImageCollectService.testOptionsOf(new ImageCollectService.ImageRunRequest(null, null, null, null, null, null,
                "API", false, false, null, true, 10))).isEmpty();
    }

    @Test
    @DisplayName("막음 — 시험 · SIM 검증 · 장애 주입 · SIM 접두 · 건수 상한 · 워커 수 · 가상 지연")
    void testOptionsAreListed() {
        assertThat(ImageCollectService.testOptionsOf(req(null, "SIMIMG", 10, 4, null, 5L, true, true,
                Map.of("SIMIMG0001", ImageStage.values()[0]))))
                .containsExactly("testRun", "simVerify", "injectFailures", "corrNoPrefix", "limit", "workers", "virtualLatencyMs");
        assertThat(ImageCollectService.testOptionsOf(req(null, null, 1, null, null, null, false, false, null))).containsExactly("limit");
    }

    private static ImageCollectService.ImageRunRequest req(List<String> corrNos, String prefix, Integer limit, Integer workers,
                                                           Boolean force, Long latency, Boolean testRun, Boolean simVerify,
                                                           Map<String, ImageStage> inject) {
        return new ImageCollectService.ImageRunRequest(corrNos, prefix, limit, workers, force, latency, "API", testRun, simVerify, inject);
    }
}
