package egovframework.unstructured.collector.voice.source;

import egovframework.unstructured.collector.common.model.BatchWindow;
import egovframework.unstructured.collector.common.model.VoiceTarget;

import java.util.List;

/** 보라미에서 수집 대상을 골라 온다 — ⚠ 원장 DB 직접 접근은 금지(2026-08-07 협의), 인터페이스 테이블/뷰 경유로 확정됐다. */
public interface BoramiSourceClient {

    /** 접견 녹음 대상을 찾는다. */
    List<VoiceTarget> findMeetTargets(BatchWindow window, List<String> speclCodes, int limit);

    /** 전화 녹음 대상을 찾는다. */
    List<VoiceTarget> findPhoneTargets(BatchWindow window, List<String> speclCodes, int limit);

    /** 접견 대상 — {@code offset} 행을 건너뛴 다음 페이지. */
    default List<VoiceTarget> findMeetTargets(BatchWindow window, List<String> speclCodes, int limit, int offset) {
        return offset == 0 ? findMeetTargets(window, speclCodes, limit) : List.of();
    }

    /** 전화 대상 — 다음 페이지. {@link #findMeetTargets(BatchWindow, List, int, int)} 와 같은 규칙. */
    default List<VoiceTarget> findPhoneTargets(BatchWindow window, List<String> speclCodes, int limit, int offset) {
        return offset == 0 ? findPhoneTargets(window, speclCodes, limit) : List.of();
    }

    /** 이 구현이 어떤 모드인지(진단·응답 표기용). */
    String mode();
}
