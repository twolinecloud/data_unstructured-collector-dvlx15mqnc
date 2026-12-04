package egovframework.unstructured.collector.common.model;

import java.util.Locale;
import java.util.Optional;

/** 비정형 파이프라인 단계 — 공통코드 C05 중 비정형 체인 4단계 {@code [수집 COLLECT] → [정제/분석 ANALYZE] → [비식별 DEIDENT] → [적재/전송 SEND]}. */
public enum StepType {

    COLLECT((short) 1, "수집"),     // 수집 — 대상 조회 · 동기화 폴더 대조/ESB 수신 · 복호화
    ANALYZE((short) 2, "정제/분석"),  // 정제/분석 — 음성 STT · 이미지 복호화와 이미지 확인
    DEIDENT((short) 3, "비식별"),    // 비식별 — 전사 텍스트 비식별(음성만)
    SEND((short) 4, "적재/전송"),     // 적재/전송 — 에이전트 커넥터 전송(음성만)
    STORE((short) 4, "저장");       // 저장 — 이미지 내부 저장소 저장 · Admin DB 매핑

    private final short seq;
    private final String label;

    StepType(short seq, String label) {
        this.seq = seq;
        this.label = label;
    }

    /** 비정형 체인 순번 — T2 {@code STEP_SEQ}. */
    public short seq() {
        return seq;
    }

    public String label() {
        return label;
    }

    /** C05 코드 → 단계. 비정형 3단계가 아니면 빈 값. */
    public static Optional<StepType> parse(String code) {
        if (code == null || code.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.of(valueOf(code.trim().toUpperCase(Locale.ROOT)));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /** C05 코드 → 단계. */
    public static StepType of(String code) {
        return parse(code).orElseThrow(() -> new IllegalArgumentException(
                "비정형 단계(C05)는 COLLECT · ANALYZE · DEIDENT · SEND · STORE 뿐이다: " + code));
    }
}
