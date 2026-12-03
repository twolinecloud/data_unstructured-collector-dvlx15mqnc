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
