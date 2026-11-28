package egovframework.unstructured.collector.common.inbound;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 시험용 시계 + 잠자기 — 잠자면 그만큼 시계가 앞당겨지고, 그 사이에 걸어 둔 일(파일 놓기 · 중단)이 일어난다.
 * 대조기 시험이 30분 대기를 실제로 기다리지 않게 한다.
 */
final class FakeTime extends Clock implements PollingArrivalReconciler.Sleeper {

    static final ZoneId KST = ZoneId.of("Asia/Seoul");

    private Instant now;
    private final TreeMap<Instant, List<Runnable>> events = new TreeMap<>();
    /** 잠잘 때마다 하는 일 — '크기가 계속 변하는 파일' 흉내. */
    private final List<Runnable> onEverySleep = new ArrayList<>();
    private long slept;

    FakeTime(LocalDateTime kst) {
        this.now = kst.atZone(KST).toInstant();
    }

    /** 지금부터 {@code after} 뒤에 한 번 한다. */
    FakeTime at(Duration after, Runnable r) {
        events.computeIfAbsent(now.plus(after), k -> new ArrayList<>()).add(r);
        return this;
    }

    FakeTime everySleep(Runnable r) {
        onEverySleep.add(r);
        return this;
    }

    /** 잔 시간 합(ms). */
    long sleptMs() {
        return slept;
    }

    @Override
    public void sleep(Duration d) {
        now = now.plus(d);
        slept += d.toMillis();
        onEverySleep.forEach(Runnable::run);
        while (!events.isEmpty() && !events.firstKey().isAfter(now)) {
            Map.Entry<Instant, List<Runnable>> e = events.pollFirstEntry();
            e.getValue().forEach(Runnable::run);
        }
    }

    @Override
    public ZoneId getZone() {
        return KST;
    }

    @Override
    public Clock withZone(ZoneId zone) {
        return this;
    }

    @Override
    public Instant instant() {
        return now;
    }
}
