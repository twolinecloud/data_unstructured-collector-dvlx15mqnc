package egovframework.unstructured.collector.voice.risk;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import egovframework.unstructured.collector.common.model.SttResult;

import java.util.Locale;

/** WF9 텍스트 전용 입력 문서 — 본 배치가 커넥터 비식별을 마친 전사({@link SttResult})로 만든다(2026-11-27). */
final class Wf9TextDocument {

    static final String SPEAKER = "UNKNOWN";
    static final String NOT_RUN = "not_run";

    /**
     * @param document 가이드 v4 6장 모양의 문서
     * @param segments 실은 구간 수
     * @param cutSec   D9 로 앞부분만 실었으면 그 길이(초), 아니면 null
     */
    record Built(
            ObjectNode document,  // 가이드 v4 6장 모양의 문서
            int segments,         // 실은 구간 수
            Double cutSec         // D9 로 앞부분만 실었으면 그 길이(초), 아니면 null
    ) {}

    private Wf9TextDocument() {
    }

    /**
     * @param masked        커넥터가 가린 전사 — 원문 전사를 넘기면 안 된다(호출자 {@link Wf9Spool#offer} 가 모드로 막는다)
     * @param contactType   접견 · 전화
     * @param occurredAt    발생 일시(ISO-8601 · KST 오프셋 포함)
     * @param analyzeMaxSec 앞에서부터 실을 길이(초) — 0 이하면 다 싣는다
     */
    static Built of(ObjectMapper om, String contactId, String contactType, String occurredAt, SttResult masked,
                    int analyzeMaxSec) {
        ObjectNode doc = om.createObjectNode();
        doc.put("function", Wf9InputGuard.FUNCTION);
        ObjectNode input = doc.putObject("input");
        input.putArray("contact_records").addObject()
                .put("contact_id", contactId)
                .put("contact_type", contactType)
                .put("occurred_at", occurredAt);
        ObjectNode sr = input.putArray("speech_results").addObject();
        sr.put("contact_id", contactId);
        ArrayNode segs = sr.putArray("segments");

        long limitMs = analyzeMaxSec > 0 ? analyzeMaxSec * 1000L : Long.MAX_VALUE;
        boolean cut = false;
        if (masked.hasSegments() && masked.segments().stream().anyMatch(s -> s.text() != null && !s.text().isBlank())) {
            for (SttResult.Segment s : masked.segments()) {
                long start = Math.round(Math.max(0, s.start()) * 1000);
                if (start >= limitMs) {
                    cut = true;
                    break;
                }
                long end = Math.round(Math.max(0, s.end()) * 1000);
                if (end <= start) {
                    end = start + 1;   // 가이드: start_ms < end_ms — 길이 0 인 구간은 1ms 로 둔다(글은 버리지 않는다)
                }
                segment(segs, segs.size() + 1, start, end, s.text());
            }
        } else {
            long end = Math.max(1, Math.round(Math.max(0, masked.duration()) * 1000));
            segment(segs, 1, 0, end, masked.text());
        }

        sr.putArray("prosody_events");
        sr.put("prosody_status", NOT_RUN);
        sr.putArray("audio_events");
        sr.put("audio_status", NOT_RUN);
        if (masked.duration() > 0) {
            sr.put("duration_ms", Math.round(masked.duration() * 1000));
        }
        return new Built(doc, segs.size(), cut ? (double) analyzeMaxSec : null);
    }

    private static void segment(ArrayNode segs, int n, long startMs, long endMs, String text) {
        segs.addObject()
                .put("segment_id", String.format(Locale.ROOT, "SEG-%04d", n))
                .put("speaker", SPEAKER)
                .put("start_ms", startMs)
                .put("end_ms", endMs)
                .put("text", text == null ? "" : text);
    }
}
