package egovframework.unstructured.collector.common.model;

import java.time.LocalDateTime;

/** 배치가 훑을 시간창 — 연속 실행의 창이 겹치므로 같은 파일을 두 번 STT 에 태우지 않게 멱등 키 기반 제외가 반드시 필요하다. */
public record BatchWindow(
        LocalDateTime from,  // 시작(포함)
        LocalDateTime to,    // 종료(미포함)
        String label         // 로그 표기용 — DAILY / PERIODIC / MANUAL
) {

    public static BatchWindow daily(LocalDateTime now) {
        LocalDateTime today = now.toLocalDate().atStartOfDay();
        return new BatchWindow(today.minusDays(1), today, "DAILY");
    }

    /** 주기배치 창 — 당일 00:00 부터 지금까지. */
    public static BatchWindow periodic(LocalDateTime now, int lagMinutes) {
        LocalDateTime todayStart = now.toLocalDate().atStartOfDay();
        LocalDateTime lag = now.minusMinutes(Math.max(0, lagMinutes));
        return new BatchWindow(lag.isBefore(todayStart) ? lag : todayStart, now, "PERIODIC");
    }

    /** [바로 실행] 창 — DB 워터마크 ~ 지금. */
    public static BatchWindow onDemand(LocalDateTime now, LocalDateTime watermark, int lookbackDays) {
        LocalDateTime from = watermark != null ? watermark : now.minusDays(Math.max(1, lookbackDays));
        return new BatchWindow(from, now, "MANUAL");
    }

    public static BatchWindow manual(LocalDateTime from, LocalDateTime to) {
        return new BatchWindow(from, to, "MANUAL");
    }

    /** T1 의 {@code EXEC_TYPE_CD} — {@code SCHEDULED} / {@code MANUAL} 둘뿐이다. */
    public String execTypeCd() {
        return "MANUAL".equals(label) ? "MANUAL" : "SCHEDULED";
    }

    /** T1 에 남길 구간의 끝 — '지금' 을 넘지 않는다. */
    public LocalDateTime recordedEnd(LocalDateTime now) {
        return to.isAfter(now) ? now : to;
    }

    /** 시각이 창 [from, to) 안에 있는가 — 조회 SQL 의 {@code CRT_DT >= from AND CRT_DT < to} 와 같은 판정. */
    public boolean contains(LocalDateTime at) {
        return at != null && !at.isBefore(from) && at.isBefore(to);
    }

    @Override
    public String toString() {
        return "%s[%s ~ %s)".formatted(label, from, to);
    }
}
