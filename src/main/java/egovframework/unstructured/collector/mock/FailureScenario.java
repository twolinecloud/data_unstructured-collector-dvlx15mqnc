package egovframework.unstructured.collector.mock;

import egovframework.unstructured.collector.image.model.ImageStage;
import egovframework.unstructured.collector.voice.batch.ResumeMode;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 장애 시나리오 — 더미 키에 박는 표식과, 그 건이 실패하는 단계 · 기대 재처리 모드. */
public enum FailureScenario {

    COLLECT_FAIL("CF", "COLLECT", ResumeMode.FULL, ImageStage.ACQUIRE, "수집"),             // 수집 단계 실패(표식 CF) — 재처리 FULL
    ANALYZE_FAIL("AF", "ANALYZE", ResumeMode.FROM_ANALYZE, ImageStage.DECRYPT, "정제/분석"),  // 정제/분석 단계 실패(표식 AF) — 재처리 FROM_ANALYZE
    SEND_FAIL("SF", "SEND", ResumeMode.FROM_SEND, ImageStage.MAP, "적재/전송"),               // 적재/전송 단계 실패(표식 SF) — 재처리 FROM_SEND
    /** 음성 전용 — 보존된 전사로 비식별부터 다시 간다(FROM_SEND). 어드민 배치 상세 '실패 상태만 보기' 확인용(2026-11-05). */
    DEIDENT_FAIL("DF", "DEIDENT", ResumeMode.FROM_SEND, null, "비식별");

    /** 이미지 재처리 — 이미지에는 단계별 재처리가 없다. 다시 돌리면 실패했던 건만 다시 처리한다(성공 건은 '변경 없음'). */
    public static final String IMAGE_RERUN = "IMAGE_RERUN";

    private static final Pattern VOICE_KEY = Pattern.compile("^(SIM|DMY)-(MEET|PHONE)-\\d{8}-(CF|AF|SF|DF)-\\d{4}$");
    private static final Pattern IMAGE_CORR = Pattern.compile("^(SIM|DMY)IMG\\d{10}(CF|AF|SF)$");

    private final String marker;
    private final String voiceStep;
    private final ResumeMode expectedResume;
    private final ImageStage imageStage;
    private final String label;

    FailureScenario(String marker, String voiceStep, ResumeMode expectedResume, ImageStage imageStage, String label) {
        this.marker = marker;
        this.voiceStep = voiceStep;
        this.expectedResume = expectedResume;
        this.imageStage = imageStage;
        this.label = label;
    }

    /** 키에 박는 두 글자. */
    public String marker() {
        return marker;
    }

    /** 음성 T2/T4 STEP_TYPE_CD — 이 단계에서 실패한다. */
    public String voiceStep() {
        return voiceStep;
    }

    /** 음성 기대 재처리 모드. */
    public ResumeMode expectedResume() {
        return expectedResume;
    }

    /** 이미지가 실패하는 단계 — 음성 전용 시나리오({@link #DEIDENT_FAIL})는 {@code null}. */
    public ImageStage imageStage() {
        return imageStage;
    }

    public String label() {
        return label;
    }

    /** 키(음성 대상 키 · 이미지 교정번호)에 박힌 시나리오. 형식이 맞지 않거나 표식이 없으면 빈 값. */
    public static Optional<FailureScenario> ofKey(String key) {
        if (key == null || key.length() < 16) {
            return Optional.empty();
        }
        Matcher m = VOICE_KEY.matcher(key);
        if (m.matches()) {
            return ofMarker(m.group(3));
        }
        m = IMAGE_CORR.matcher(key);
        if (m.matches()) {
            return ofMarker(m.group(2));
        }
        return Optional.empty();
    }

    private static Optional<FailureScenario> ofMarker(String marker) {
        for (FailureScenario s : values()) {
            if (s.marker.equals(marker)) {
                return Optional.of(s);
            }
        }
        return Optional.empty();
    }
}
