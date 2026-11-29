package egovframework.unstructured.collector.common.model;

import java.util.List;

/** STT 결과 — Whisper 표준 JSON 의 모양을 따른다. */
public record SttResult(
        String text,             // 인식 전문
        String engine,           // 엔진 표기(로그용)
        double duration,         // 오디오 길이(초)
        boolean fromSource,      // 보라미가 이미 가지고 있던 STT 를 가져온 것인지 — 우리가 돌린 게 아니면 true
        String language,         // 감지 언어(ISO 639-1, 예 {@code ko})
        List<Segment> segments   // 구간별 전사
) {

    /** 구간 하나 — Whisper {@code segments[]} 의 항목. */
    public record Segment(
            int id,        // 구간 번호(0부터)
            double start,  // 시작 시각(초)
            double end,    // 종료 시각(초)
            String text    // 이 구간의 전사
    ) { }

    /** 빈 목록·null 방어 — 레코드는 넘겨받은 그대로 들고 있으므로 여기서 한 번 다듬는다. */
    public SttResult {
        segments = (segments == null) ? List.of() : List.copyOf(segments);
    }

    /** 구간 없이 전문만 있는 결과 — 기존 호출부와 Mock·재사용 경로가 쓴다. */
    public SttResult(String text, String engine, int durationSec, boolean fromSource) {
        this(text, engine, durationSec, fromSource, null, List.of());
    }

    /** 오디오 길이를 정수 초로 — T4·산출물 메타가 정수로 남긴다. */
    public int durationSec() {
        return (int) Math.round(duration);
    }

    public int charCount() {
        return text == null ? 0 : text.length();
    }

    public boolean isEmpty() {
        return text == null || text.isBlank();
    }

    public boolean hasSegments() {
        return segments != null && !segments.isEmpty();
    }

    /** 비식별된 텍스트로 바꾼 결과 — 구간 텍스트도 같이 바꾼다. */
    public SttResult withText(String replaced) {
        return withDeidentified(replaced, null);
    }

    /** 비식별 결과로 바꾼다 — 구간 텍스트를 비식별 쪽이 따로 가려 돌려줬으면(같은 개수) 그것을 쓰고, 아니면 {@link #withText} 규칙(줄 맞춤 · 안 맞으면 비움)을 따른다. */
    public SttResult withDeidentified(String replaced, List<String> maskedSegments) {
        if (replaced == null) {
            return this;
        }
        if (hasSegments() && maskedSegments != null && maskedSegments.size() == segments.size()) {
            java.util.List<Segment> out = new java.util.ArrayList<>(segments.size());
            for (int i = 0; i < segments.size(); i++) {
                Segment s = segments.get(i);
                String t = maskedSegments.get(i);
                out.add(new Segment(s.id(), s.start(), s.end(), t == null ? "" : t));
            }
            return new SttResult(replaced, engine, duration, fromSource, language, out);
        }
        if (replaced.equals(text)) {
            return this;
        }
        List<Segment> segs = segments;
        if (hasSegments()) {
            String[] lines = replaced.split("\\R", -1);
            java.util.List<Segment> out = new java.util.ArrayList<>(segments.size());
            boolean aligned = lines.length == segments.size();
            for (int i = 0; i < segments.size(); i++) {
                Segment s = segments.get(i);
                out.add(new Segment(s.id(), s.start(), s.end(), aligned ? lines[i] : ""));
            }
            segs = out;
        }
        return new SttResult(replaced, engine, duration, fromSource, language, segs);
    }
}
