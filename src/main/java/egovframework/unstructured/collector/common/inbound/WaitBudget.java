package egovframework.unstructured.collector.common.inbound;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * 대기 예산 — <b>배치 하나가 같이 쓴다</b>(계획서 2.3.1). 사진은 청크(2,000명)마다 대조하지만 마감 시각은 하나라서, 첫 청크가 기다린
 * 만큼 뒤 청크는 덜 기다린다(전체 상한 = {@code reconcile.budget-min}).
 *
 * @param deadline  이 시각이 지나면 더 기다리지 않는다
 * @param interval  미도착이 있을 때 다시 볼 간격({@code reconcile.interval-sec})
 * @param maxRounds 한 번 대조에서 폴더를 볼 최대 횟수 — 1 이면 한 번 보고 끝(재처리 · 주기 배치)
 */
public record WaitBudget(Instant deadline, Duration interval, int maxRounds) {

    public WaitBudget {
        interval = interval == null || interval.isNegative() ? Duration.ZERO : interval;
        maxRounds = Math.max(1, maxRounds);
    }

    /** 지금부터 {@code budget} 동안 {@code interval} 마다 다시 본다. 횟수는 {@code maxRounds} 까지. */
    public static WaitBudget of(Clock clock, Duration budget, Duration interval, int maxRounds) {
        Duration b = budget == null || budget.isNegative() ? Duration.ZERO : budget;
        return new WaitBudget(clock.instant().plus(b), interval, maxRounds);
    }

    /** 한 번 보고 끝 — 기다리지 않는다. */
    public static WaitBudget lookOnce(Clock clock) {
        return new WaitBudget(clock.instant(), Duration.ZERO, 1);
    }

    /** 남은 예산(음수면 0). */
    public Duration remaining(Clock clock) {
        Duration left = Duration.between(clock.instant(), deadline);
        return left.isNegative() ? Duration.ZERO : left;
    }

    /** 다시 볼 수 있는 예산인가. */
    public boolean waits() {
        return maxRounds > 1 && !interval.isZero();
    }

    /** 로그 표기 — '예산 30분 · 간격 300초' 또는 '한 번 보기(기다리지 않음)'. */
    public String describe(Clock clock) {
        if (!waits()) {
            return "한 번 보기(기다리지 않음)";
        }
        return "남은 예산 " + human(remaining(clock)) + " · 간격 " + interval.toSeconds() + "초"
                + (maxRounds == Integer.MAX_VALUE ? "" : " · 최대 " + maxRounds + "회");
    }

    /** 사람이 읽는 시간 — 60초 넘으면 분(올림 없이), 아니면 초. */
    public static String human(Duration d) {
        long s = Math.max(0, d.toSeconds());
        return s >= 60 ? (s / 60) + "분" + (s % 60 == 0 ? "" : " " + (s % 60) + "초") : s + "초";
    }
}
