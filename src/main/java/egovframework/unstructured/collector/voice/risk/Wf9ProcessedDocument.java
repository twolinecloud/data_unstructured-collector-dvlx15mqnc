package egovframework.unstructured.collector.voice.risk;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.Iterator;

/** 온프레미스 전처리(audio/process) 원문서 — 분석 길이(D9) 밖 구간 · 사건을 덜어 낸 사본(가리기 전 · 커넥터 speech-results 가 가린다). */
final class Wf9ProcessedDocument {

    private Wf9ProcessedDocument() {
    }

    /**
     * @param raw           audio/process 응답 {function, input{contact_records, speech_results}}
     * @param analyzeMaxSec 앞에서부터 실을 길이(초) — 0 이하면 다 싣는다
     * @return 모양이 다르면 null(호출자는 텍스트 전용 문서로 간다)
     */
    static Wf9TextDocument.Built of(JsonNode raw, int analyzeMaxSec) {
        if (raw == null || !raw.isObject() || !raw.path("input").path("speech_results").isArray()) {
            return null;
        }
        ObjectNode doc = ((ObjectNode) raw).deepCopy();
        long limitMs = analyzeMaxSec > 0 ? analyzeMaxSec * 1000L : Long.MAX_VALUE;
        boolean cut = false;
        int segments = 0;
        for (JsonNode sr : doc.path("input").path("speech_results")) {
            if (!sr.isObject()) {
                continue;
            }
            cut |= dropFrom(sr.get("segments"), limitMs);
            dropFrom(sr.get("prosody_events"), limitMs);
            dropFrom(sr.get("audio_events"), limitMs);
            JsonNode segs = sr.get("segments");
            segments += segs != null && segs.isArray() ? segs.size() : 0;
        }
        return new Wf9TextDocument.Built(doc, segments, cut ? (double) analyzeMaxSec : null);
    }

    /**
     * 커넥터가 가린 문서에 코드 칸만 원래 값으로 되돌린다 — speech-results 는 글 칸을 다 가려 화자 · 상태 · 사건 코드까지 바뀐다(12-03 개발계).
     * WF9 규격의 정해진 값(또는 구간 ID 꼴)일 때만 되돌리므로 개인정보는 돌아오지 않는다 · 배열 길이가 다르면 그 배열은 두고 간다.
     *
     * @return 되돌린 칸 수
     */
    static int restoreCodes(JsonNode original, JsonNode masked) {
        JsonNode os = original == null ? null : original.path("input").path("speech_results");
        JsonNode ms = masked == null ? null : masked.path("input").path("speech_results");
        if (os == null || ms == null || !os.isArray() || !ms.isArray() || os.size() != ms.size()) {
            return 0;
        }
        int n = 0;
        for (int i = 0; i < os.size(); i++) {
            JsonNode o = os.get(i);
            JsonNode m = ms.get(i);
            n += code(o, m, "prosody_status", Wf9InputGuard.PROSODY_STATUSES);
            n += code(o, m, "audio_status", Wf9InputGuard.AUDIO_STATUSES);
            n += each(o.get("segments"), m.get("segments"), (a, b) ->
                    code(a, b, "speaker", Wf9InputGuard.SPEAKERS) + code(a, b, "segment_id", null));
            n += each(o.get("prosody_events"), m.get("prosody_events"), (a, b) ->
                    code(a, b, "feature", Wf9InputGuard.PROSODY_FEATURES) + code(a, b, "direction", Wf9InputGuard.DIRECTIONS));
            n += each(o.get("audio_events"), m.get("audio_events"), (a, b) ->
                    code(a, b, "event_type", Wf9InputGuard.AUDIO_EVENT_TYPES));
        }
        return n;
    }

    /** 구간 ID 꼴 — 영문 접두 · 숫자만(예: SEG-0001) · 이 꼴이 아니면 되돌리지 않는다. */
    private static final java.util.regex.Pattern SEGMENT_ID = java.util.regex.Pattern.compile("[A-Za-z]{0,8}[-_]?\\d{1,6}");

    private static int each(JsonNode oa, JsonNode ma, java.util.function.ToIntBiFunction<JsonNode, JsonNode> f) {
        if (oa == null || ma == null || !oa.isArray() || !ma.isArray() || oa.size() != ma.size()) {
            return 0;
        }
        int n = 0;
        for (int k = 0; k < oa.size(); k++) {
            n += f.applyAsInt(oa.get(k), ma.get(k));
        }
        return n;
    }

    /** allowed 가 null 이면 구간 ID 꼴로 본다. */
    private static int code(JsonNode o, JsonNode m, String field, java.util.Set<String> allowed) {
        if (!o.isObject() || !m.isObject() || !o.path(field).isTextual()) {
            return 0;
        }
        String v = o.get(field).asText().strip();
        boolean ok = allowed == null ? SEGMENT_ID.matcher(v).matches() : allowed.contains(v);
        if (!ok || v.equals(m.path(field).asText(null))) {
            return 0;
        }
        ((ObjectNode) m).put(field, v);
        return 1;
    }

    /** start_ms 가 한도 이상인 항목을 뺀다 — 뺀 것이 있으면 true. */
    private static boolean dropFrom(JsonNode arr, long limitMs) {
        if (arr == null || !arr.isArray() || limitMs == Long.MAX_VALUE) {
            return false;
        }
        boolean dropped = false;
        Iterator<JsonNode> it = ((ArrayNode) arr).elements();
        while (it.hasNext()) {
            JsonNode n = it.next();
            if (n.path("start_ms").isNumber() && n.path("start_ms").asDouble() >= limitMs) {
                it.remove();
                dropped = true;
            }
        }
        return dropped;
    }
}
