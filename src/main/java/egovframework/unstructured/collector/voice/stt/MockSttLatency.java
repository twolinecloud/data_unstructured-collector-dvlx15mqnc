package egovframework.unstructured.collector.voice.stt;

import egovframework.unstructured.collector.common.model.VoiceKind;
import lombok.extern.log4j.Log4j2;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/** STT MOCK 의 가상 지연과 타임아웃 — NPU 변환 시간을 흉내 낸다. */
@Log4j2
@Component
public class MockSttLatency {

    public enum Mode {
        FIXED,  // 고정 지연
        RANGE   // 지연에 흔들림(jitter)을 준다
    }

    /** 한 번에 적용되는 설정 — 여러 워커가 동시에 읽으므로 통째로 바꾼다. */
    private record Setting(Mode mode, long meetMs, long phoneMs, int jitterPercent, long timeoutMs, boolean fastForward,
                           String source) {}

    private final Setting base;
    private volatile Setting current;

    public MockSttLatency(@Value("${voice.stt.mock-latency-ms:0}") long baseLatencyMs) {
        long ms = Math.max(0L, baseLatencyMs);
        this.base = new Setting(Mode.FIXED, ms, ms, 0, 0L, false, "설정(voice.stt.mock-latency-ms)");
        this.current = base;
    }

    /** 성능 시험 설정을 건다. */
    public void apply(Mode mode, long meetMs, long phoneMs, int jitterPercent, long timeoutMs) {
        apply(mode, meetMs, phoneMs, jitterPercent, timeoutMs, false);
    }

    /** 위와 같되, {@code fastForward} 면 기다리지 않고 처리 시간을 가상으로만 적는다. */
    public void apply(Mode mode, long meetMs, long phoneMs, int jitterPercent, long timeoutMs, boolean fastForward) {
        int j = mode == Mode.RANGE ? Math.max(0, Math.min(100, jitterPercent)) : 0;
        this.current = new Setting(mode, Math.max(0L, meetMs), Math.max(0L, phoneMs), j, Math.max(0L, timeoutMs),
                fastForward, "성능 시험");
        log.info("[STT:MOCK] 건당 처리 시간 — 접견 {}ms · 전화 {}ms{}{} · {}", meetMs, phoneMs,
                j > 0 ? " (±" + j + "%)" : " (고정)", timeoutMs > 0 ? " · 타임아웃 " + timeoutMs + "ms" : "",
                fastForward ? "고속 모드(기다리지 않음 · 가상 시간 합산)" : "실제 대기");
    }

    /** 고속 모드인가 — 기다리지 않고 가상 시간만 적는다. */
    public boolean fastForward() {
        return current.fastForward();
    }

    /** 설정값으로 되돌린다. */
    public void clear() {
        this.current = base;
    }

    /** 이번 건의 지연(ms) — 트랙 기준값, 범위면 ±폭 안의 난수. */
    public long draw(VoiceKind kind) {
        Setting s = current;
        long b = kind == VoiceKind.MEET ? s.meetMs() : s.phoneMs();
        if (s.jitterPercent() <= 0 || b <= 0) {
            return b;
        }
        long lo = Math.max(0L, Math.round(b * (100 - s.jitterPercent()) / 100d));
        long hi = Math.round(b * (100 + s.jitterPercent()) / 100d);
        return hi <= lo ? lo : ThreadLocalRandom.current().nextLong(lo, hi + 1);
    }

    /** 타임아웃(ms). 0 이면 흉내 내지 않는다. */
    public long timeoutMs() {
        return current.timeoutMs();
    }

    public Map<String, Object> snapshot() {
        Setting s = current;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("mode", s.mode().name());
        m.put("meetMs", s.meetMs());
        m.put("phoneMs", s.phoneMs());
        m.put("jitterPercent", s.jitterPercent());
        m.put("timeoutMs", s.timeoutMs());
        m.put("fastForward", s.fastForward());
        m.put("source", s.source());
        return m;
    }
}
