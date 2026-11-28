package egovframework.unstructured.collector.common.inbound;

import egovframework.unstructured.collector.common.config.VoiceProperties;
import egovframework.unstructured.collector.common.config.VoiceProperties.InboundNaming;
import lombok.extern.log4j.Log4j2;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;

/**
 * 기대 목록 대조기(2-2 · 계획서 2.3.2) — 폴더를 한 번 읽고({@link InboundLocator}) 기대 목록 전체를 맞춘다.
 *
 * <ol>
 *   <li><b>한 번 보기</b>: 인덱스에서 이름을 찾는다. 같은 폴더에 같은 이름이 둘이면 그 건은 '모호'로 끝낸다</li>
 *   <li><b>쓰기 끝 판정</b>: 찾은 파일을 <b>한꺼번에</b> 한 번 더 본다({@code voice.sync.stable-check-ms} 뒤 크기 비교).
 *       건마다 기다리면 1,300건 × 1.5초 = 30분이다. 크기가 0 이거나 바뀌었으면 다음 회차에 다시 본다</li>
 *   <li><b>다시 보기</b>: 미도착이 있으면 간격({@code reconcile.interval-sec}) 뒤 다시. 예산({@link WaitBudget#deadline()})이나
 *       최대 횟수를 넘기면 멈춘다. 보라미 끝 표식이 오늘 있으면 더 기다리지 않는다</li>
 *   <li><b>중단</b>: 기다리는 중에도 {@value #CANCEL_POLL_MS}ms 마다 보고 곧바로 멈춘다</li>
 *   <li><b>폴더를 못 읽으면</b> 기다리지 않는다 — 받을 건 전부를 그 사유로 실패시킨다</li>
 * </ol>
 *
 * <p>사유에는 찾는 이름({@code {DOC_ID}.*})과 기다린 시간만 넣는다. 교정번호는 넣지 않는다(T4 에 그대로 남는다).
 * 경로는 폴더를 못 읽었을 때 그 폴더(설정 경로)만 넣는다.</p>
 */
@Log4j2
public class PollingArrivalReconciler implements ArrivalReconciler {

    /** 기다리는 동안 중단 요청을 보는 간격. */
    static final long CANCEL_POLL_MS = 200L;
    /** 쓰기가 끝나지 않은 건의 사유 머리말 — 건수를 셀 때도 쓴다. */
    static final String WRITING = "쓰기가 끝나지 않았다";
    /** 미도착(이름이 아예 없던 건)의 사유 머리말 — 사진 미도착 장부가 이것만 적는다({@link #isMissing}). */
    static final String MISSING = "동기화 폴더에 파일이 없다";
    /** 대조 중 중단 사유 — 호출자는 중단 건을 이 사유가 아니라 배치 중단 규칙으로 남긴다. */
    public static final String CANCELED = "중단됨 — 동기화 폴더 대조 중 사용자가 멈췄습니다";

    /** 잠자기 — 시험이 가짜 시계를 앞당기는 것으로 바꿔 끼운다. */
    @FunctionalInterface
    public interface Sleeper {
        void sleep(Duration d) throws InterruptedException;
    }

    private final InboundLocator locator;
    private final VoiceProperties props;
    private final Clock clock;
    private final Sleeper sleeper;

    public PollingArrivalReconciler(InboundLocator locator, VoiceProperties props, Clock clock, Sleeper sleeper) {
        this.locator = locator;
        this.props = props;
        this.clock = clock;
        this.sleeper = sleeper;
    }

    /** 실제 잠자기. */
    public static Sleeper threadSleeper() {
        return d -> Thread.sleep(Math.max(0L, d.toMillis()));
    }

    @Override
    public Reconciled reconcile(InboundKind kind, Collection<InboundKey> waitKeys, Collection<InboundKey> onceKeys,
                                WaitBudget budget, BooleanSupplier canceled, RoundListener listener) {
        InboundNaming naming = props.inbound().naming();
        long stableMs = Math.max(0L, props.sync().stableCheckMs());
        BooleanSupplier stop = canceled == null ? () -> false : canceled;
        Instant t0 = clock.instant();

        Set<InboundKey> waiting = new LinkedHashSet<>(waitKeys == null ? List.of() : waitKeys);
        Set<InboundKey> once = new LinkedHashSet<>(onceKeys == null ? List.of() : onceKeys);
        once.removeAll(waiting);
        List<InboundKey> all = new ArrayList<>(waiting);
        all.addAll(once);
        Map<InboundKey, Reconciled.Arrival> arrived = new LinkedHashMap<>();
        Map<InboundKey, String> failed = new LinkedHashMap<>();
        Map<InboundKey, String> writing = new HashMap<>();   // 쓰기가 끝나지 않은 건 — 다음 회차에 다시 본다
        int ambiguous = 0;

        // 찾을 이름이 없는 건 — 기다려도 소용없다
        for (InboundKey k : all) {
            if (!k.searchable(naming)) {
                failed.put(k, naming == InboundNaming.ORIGINAL
                        ? "동기화 폴더에서 찾을 이름이 없다 — 원본 파일명이 비어 있다"
                        : "동기화 폴더에서 찾을 이름이 없다 — 공통파일 DOC_ID 가 비어 있다");
            }
        }
        waiting.removeAll(failed.keySet());
        once.removeAll(failed.keySet());
        if (waiting.isEmpty() && once.isEmpty()) {
            return new Reconciled(true, kind, arrived, failed, 0, 0, 0, 0, Duration.ZERO, false, false, null, null);
        }
        log.info("[Inbound:{}] 대조 시작 — 기다릴 {}건 · 한 번만 볼 {}건 · {} · 폴더 {}", kind, waiting.size(), once.size(),
                budget.describe(clock), slash(locator.root(kind)));

        InboundIndex index = null;
        int rounds = 0;
        boolean stopped = false;
        boolean done = false;
        while (true) {
            try {
                index = locator.snapshot(kind);
            } catch (InboundUnreadableException e) {
                String why = e.getMessage();
                for (InboundKey k : waiting) {
                    failed.put(k, why);
                }
                for (InboundKey k : once) {
                    failed.put(k, why);
                }
                log.error("[Inbound:{}] {} — 기다리지 않고 받을 {}건을 실패로 둔다", kind, why, waiting.size() + once.size());
                return new Reconciled(true, kind, arrived, failed, ambiguous, 0, 0, rounds + 1,
                        Duration.between(t0, clock.instant()), false, false, null, why);
            }
            rounds++;

            Map<InboundKey, InboundIndex.Lookup> candidates = new LinkedHashMap<>();
            for (InboundKey k : union(waiting, once)) {
                InboundIndex.Lookup l = index.find(k, naming);
                switch (l.status()) {
                    case FOUND -> candidates.put(k, l);
                    case AMBIGUOUS -> {
                        failed.put(k, "같은 이름의 파일이 둘 이상이다 — " + names(l.conflicts()) + " · 보라미 확인");
                        ambiguous++;
                        waiting.remove(k);
                        once.remove(k);
                    }
                    case MISSING -> writing.remove(k);
                }
            }

            // 쓰기 끝 판정 — 찾은 파일을 한꺼번에 한 번 더 본다
            if (!candidates.isEmpty()) {
                if (stableMs > 0 && sleepCancelable(Duration.ofMillis(stableMs), stop)) {
                    stopped = true;
                }
                for (Map.Entry<InboundKey, InboundIndex.Lookup> c : candidates.entrySet()) {
                    InboundKey k = c.getKey();
                    InboundIndex.Entry e = c.getValue().chosen();
                    long now = sizeOf(e.path());
                    if (now > 0 && now == e.size()) {
                        arrived.put(k, new Reconciled.Arrival(e.path(), now, e.ext(),
                                c.getValue().copies().stream().map(InboundIndex.Entry::path).toList()));
                        writing.remove(k);
                        waiting.remove(k);
                        once.remove(k);
                        if (!k.ext().isEmpty() && !e.ext().isEmpty() && !k.ext().equals(e.ext())) {
                            log.warn("[Inbound:{}] 확장자가 공통파일과 다르다 — {} (기대 .{}) · 형식은 매직 넘버로 본다", kind, e.name(), k.ext());
                        }
                    } else {
                        writing.put(k, now < 0 ? "동기화 파일이 대조 중에 사라졌다 — " + e.name()
                                : now == 0 ? WRITING + " — " + e.name() + " (크기 0)"
                                : WRITING + " — " + e.name() + " (크기 " + e.size() + " → " + now + " bytes)");
                    }
                }
            }

            // 한 번만 볼 건은 첫 회차로 끝
            for (InboundKey k : once) {
                failed.put(k, writing.getOrDefault(k, missingReason(k, naming, "한 번 확인 · 기다리지 않음")));
            }
            once.clear();

            Duration next = Duration.ZERO;
            boolean more = !waiting.isEmpty() && !stopped;
            if (more && stop.getAsBoolean()) {
                stopped = true;
                more = false;
            }
            if (more && index.doneMarker()) {
                done = true;
                more = false;
                log.info("[Inbound:{}] 보라미 끝 표식을 봤다 — 남은 {}건은 더 기다리지 않는다", kind, waiting.size());
            }
            if (more && rounds >= budget.maxRounds()) {
                more = false;
            }
            if (more) {
                Duration left = budget.remaining(clock);
                next = budget.interval().compareTo(left) < 0 ? budget.interval() : left;
                more = !next.isZero();
            }
            if (listener != null) {
                try {
                    listener.onRound(rounds, all.size(), arrived.size(), more ? next : Duration.ZERO);
                } catch (RuntimeException ex) {
                    log.debug("[Inbound:{}] 진행 알림 실패 — {}", kind, ex.getMessage());
                }
            }
            if (!more) {
                break;
            }
            log.info("[Inbound:{}] 대조 {}회 — 도착 {} · 남은 {} · 모호 {} · {} 뒤 다시 본다({})", kind, rounds, arrived.size(),
                    waiting.size(), ambiguous, WaitBudget.human(next), budget.describe(clock));
            if (sleepCancelable(next, stop)) {
                stopped = true;
                break;
            }
        }

        Duration waited = Duration.between(t0, clock.instant());
        String waitedLabel = (rounds <= 1 ? "한 번 확인 · 기다리지 않음" : WaitBudget.human(waited) + " 대기")
                + (done ? " · 보라미 끝 표식 확인" : "");
        for (InboundKey k : waiting) {
            String w = writing.get(k);
            failed.put(k, stopped ? CANCELED : w != null ? w : missingReason(k, naming, waitedLabel));
        }
        int unstable = (int) failed.values().stream().filter(v -> v.startsWith(WRITING)).count();
        int extras = index.extrasAgainst(all, naming);
        Reconciled r = new Reconciled(true, kind, arrived, failed, ambiguous, unstable, extras, rounds, waited, stopped, done,
                index, null);
        log.info("[Inbound:{}] 대조 끝 — {}", kind, r.summary());
        if (index.total() == 0 && !failed.isEmpty() && !stopped) {
            log.warn("[Inbound:{}] 동기화 폴더가 비어 있다 — 보라미 배치 확인 ({})", kind, slash(index.root()));
        }
        return r;
    }

    /** 미도착 사유 — 찾는 이름과 기다린 시간만. */
    static String missingReason(InboundKey k, InboundNaming naming, String waited) {
        return MISSING + " — " + k.expectedLabel(naming) + " · " + waited;
    }

    /**
     * 미도착 사유인가 — 이름이 폴더에 아예 없던 건. 같은 이름 둘 · 쓰기 안 끝남 · 폴더를 못 읽음 · 중단은 아니다
     * (그런 건은 보라미가 안 넣은 것이 아니라 다른 문제라 사진 미도착 장부에 적지 않는다).
     */
    public static boolean isMissing(String reason) {
        return reason != null && reason.startsWith(MISSING + " — ");
    }

    /**
     * {@code d} 동안 잔다 — {@value #CANCEL_POLL_MS}ms 마다 중단 요청을 본다.
     *
     * @return 중단 요청(또는 인터럽트)으로 멈췄으면 true
     */
    private boolean sleepCancelable(Duration d, BooleanSupplier stop) {
        long left = d.toMillis();
        while (left > 0) {
            if (stop.getAsBoolean()) {
                return true;
            }
            long step = Math.min(left, CANCEL_POLL_MS);
            try {
                sleeper.sleep(Duration.ofMillis(step));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return true;
            }
            left -= step;
        }
        return stop.getAsBoolean();
    }

    /** 지금 크기 — 사라졌으면 -1. 이름은 목록에서 얻은 것이라 negative dentry 문제가 없다. */
    private static long sizeOf(Path p) {
        try {
            return Files.size(p);
        } catch (IOException | SecurityException e) {
            return -1L;
        }
    }

    private static List<InboundKey> union(Set<InboundKey> a, Set<InboundKey> b) {
        List<InboundKey> out = new ArrayList<>(a.size() + b.size());
        out.addAll(a);
        out.addAll(b);
        return out;
    }

    private static String names(List<InboundIndex.Entry> entries) {
        return entries.stream().map(InboundIndex.Entry::name).sorted().collect(Collectors.joining(", "));
    }

    private static String slash(Path p) {
        return p == null ? "(없음)" : p.toString().replace('\\', '/');
    }
}
