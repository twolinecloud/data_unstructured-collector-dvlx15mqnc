package egovframework.unstructured.collector.common.inbound;

import egovframework.unstructured.collector.common.config.VoiceProperties;

import java.time.Clock;
import java.time.Duration;

/**
 * 동기화 폴더 대조를 얼마나 기다릴지 — 배치 종류로 정한다(계획서 2.3.2 '재처리' · 3.2-9 주기배치).
 */
public enum WaitPolicy {

    /** 일배치 · 바로 실행 — 예산({@code reconcile.budget-min}) 안에서 간격({@code reconcile.interval-sec})마다 다시 본다. */
    WAIT,
    /**
     * 주기 배치 — 한 번 보고 끝. 보라미는 하루 한 번 넣으므로 주기 창에서 기다려 봐야 오지 않고, 매번 30분씩 늦어질 뿐이다
     * (R4 · 접견은 일배치만 권장). 못 받은 건은 다음 일배치가 다시 집는다(멱등 표식이 없다).
     */
    LOOK_ONCE,
    /** 긴급 재처리(같은 실행 ID 로 다시 연 배치) — {@code reconcile.reopen-rounds} 회까지(기본 1 = 한 번 보고 끝). */
    REOPEN;

    /**
     * @param windowLabel 배치 창 표기 — DAILY · PERIODIC · MANUAL
     * @param reopened    다시 연 배치(긴급 재처리)인가
     */
    public static WaitPolicy of(String windowLabel, boolean reopened) {
        if (reopened) {
            return REOPEN;
        }
        return "PERIODIC".equals(windowLabel) ? LOOK_ONCE : WAIT;
    }

    /** 지금부터 예산을 연다. */
    public WaitBudget open(VoiceProperties.Reconcile rc, Clock clock) {
        Duration budget = Duration.ofMinutes(Math.max(0, rc.budgetMin()));
        Duration interval = Duration.ofSeconds(Math.max(0, rc.intervalSec()));
        return switch (this) {
            case WAIT -> WaitBudget.of(clock, budget, interval, Integer.MAX_VALUE);
            case LOOK_ONCE -> WaitBudget.lookOnce(clock);
            case REOPEN -> WaitBudget.of(clock, budget, interval, Math.max(1, rc.reopenRounds()));
        };
    }
}
