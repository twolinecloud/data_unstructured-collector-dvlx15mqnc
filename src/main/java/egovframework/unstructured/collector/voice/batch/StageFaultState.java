package egovframework.unstructured.collector.voice.batch;

import lombok.extern.log4j.Log4j2;
import org.springframework.stereotype.Component;

import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/** 단계별 장애 주입 — COLLECT · ANALYZE · DEIDENT · SEND 를 따로 켜고 끈다. */
@Log4j2
@Component
public class StageFaultState {

    /** T4 {@code STEP_TYPE_CD}(C05) 와 같은 단위. */
    public enum Stage {
        COLLECT,  // 수집
        ANALYZE,  // 정제/분석
        DEIDENT,  // 비식별
        SEND      // 전송
    }

    /** OFF = 정상 · ALL = 전건 실패 · PARTIAL = 정해진 건수만 실패(나머지 성공). */
    public enum Mode {
        OFF,      // 정상
        ALL,      // 전건 실패
        PARTIAL   // 정해진 건수만 실패(나머지 성공)
    }

    /** 부분 성공의 기본 실패 비율(%) — 10건 중 1건. */
    public static final int DEFAULT_FAIL_PERCENT = 10;

    private final Map<Stage, Mode> modes = new EnumMap<>(Stage.class);
    private final Map<Stage, Integer> failPercent = new EnumMap<>(Stage.class);
    /** 이번 배치에서 이 단계에 남은 실패 건수(PARTIAL 전용). */
    private final Map<Stage, AtomicInteger> quota = new EnumMap<>(Stage.class);
    private final Map<Stage, AtomicInteger> injected = new EnumMap<>(Stage.class);

    public StageFaultState() {
        for (Stage s : Stage.values()) {
            modes.put(s, Mode.OFF);
            failPercent.put(s, DEFAULT_FAIL_PERCENT);
            quota.put(s, new AtomicInteger(0));
            injected.put(s, new AtomicInteger(0));
        }
    }

    // ── 설정 ──────────────────────────────────────────────────────────────

    /** 한 단계의 장애 모드를 바꾼다. */
    public synchronized void set(Stage stage, Mode mode, Integer percent) {
        modes.put(stage, mode == null ? Mode.OFF : mode);
        if (percent != null) {
            if (percent < 1 || percent > 100) {
                throw new IllegalArgumentException("실패 비율은 1~100 이어야 한다: " + percent);
            }
            failPercent.put(stage, percent);
        }
        log.info("[Fault] {} → {}{}", stage, modes.get(stage),
                modes.get(stage) == Mode.PARTIAL ? " (실패율 " + failPercent.get(stage) + "%)" : "");
    }

    /** 전부 끈다 — 시나리오를 바꿀 때 앞 설정이 남아 간섭하지 않게. */
    public synchronized void clear() {
        for (Stage s : Stage.values()) {
            modes.put(s, Mode.OFF);
        }
        log.info("[Fault] 전 단계 해제");
    }

    public boolean anyOn() {
        return modes.values().stream().anyMatch(m -> m != Mode.OFF);
    }

    // ── 배치 ──────────────────────────────────────────────────────────────

    /** 배치 시작 — 이번 회차에 단계별로 몇 건을 실패시킬지 정한다. */
    public synchronized void beginBatch(int total) {
        for (Stage s : Stage.values()) {
            injected.get(s).set(0);
            int q = 0;
            if (modes.get(s) == Mode.ALL) {
                q = Integer.MAX_VALUE;
            } else if (modes.get(s) == Mode.PARTIAL) {
                // 최소 1건 — 작은 배치에서 0건이 되면 스위치가 안 먹는 것처럼 보인다
                q = Math.max(1, Math.round(total * failPercent.get(s) / 100f));
            }
            quota.get(s).set(q);
        }
        if (anyOn()) {
            log.info("[Fault] 배치 시작 — 대상 {}건 · 계획 {}", total, plan());
        }
    }

    /** 이 단계에서 이 건을 실패시킬지 판정 — ⚠ 부를 때마다 할당량이 줄어드니 판정용으로 두 번 부르지 않는다. */
    public boolean shouldFail(Stage stage) {
        Mode m = modes.get(stage);
        if (m == Mode.OFF) {
            return false;
        }
        if (quota.get(stage).getAndUpdate(v -> v > 0 ? v - 1 : 0) <= 0) {
            return false;
        }
        injected.get(stage).incrementAndGet();
        return true;
    }

    /** 실패시킬 때 던질 예외 — 시나리오마다 사유가 달라 메시지를 받는다. */
    public static IllegalStateException fault(Stage stage, String reason) {
        return new IllegalStateException("[주입된 장애/" + stage + "] " + reason);
    }

    // ── 조회 ──────────────────────────────────────────────────────────────

    public Map<String, Object> snapshot() {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Stage s : Stage.values()) {
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("mode", modes.get(s).name());
            one.put("failPercent", failPercent.get(s));
            one.put("injected", injected.get(s).get());
            out.put(s.name(), one);
        }
        out.put("anyOn", anyOn());
        return out;
    }

    private String plan() {
        StringBuilder sb = new StringBuilder();
        for (Stage s : Stage.values()) {
            if (modes.get(s) == Mode.OFF) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(" · ");
            }
            int q = quota.get(s).get();
            sb.append(s).append('=').append(modes.get(s) == Mode.ALL ? "전건" : q + "건");
        }
        return sb.toString();
    }
}
