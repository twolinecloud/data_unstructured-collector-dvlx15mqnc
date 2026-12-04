package egovframework.unstructured.collector.common.inbound;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** 배치 단위 대조 결과 — 회의 D3 의 '건수 대조'(계획서 2.3.2). */
public record Reconciled(
        boolean used,                      // 대조를 했나 — 받을 건이 없으면 하지 않는다({@link #notUsed()})
        InboundKind kind,
        Map<InboundKey, Arrival> arrived,  // 도착해 쓰기가 끝난 건 → 파일
        Map<InboundKey, String> failed,    // 못 받은 건 → 사유(미도착 · 같은 이름 둘 이상 · 쓰기 안 끝남 · 폴더를 못 읽음)
        int ambiguous,                     // failed 중 같은 이름이 둘 이상인 건 수
        int unstable,                      // failed 중 쓰기가 끝나지 않은 건 수(크기 0 · 크기가 계속 변함)
        int extras,                        // 마지막으로 읽은 폴더에서 기대 목록 어느 건에도 걸리지 않은 파일 수(대상 밖)
        int rounds,                        // 폴더를 본 횟수
        Duration waited,                   // 대조에 쓴 시간
        boolean canceled,                  // 중단 요청으로 멈췄나
        boolean doneMarker,                // 보라미 끝 표식을 보고 기다림을 끊었나
        InboundIndex index,                // 마지막으로 읽은 폴더 — 정리(변경 없음 건의 파일 찾기)가 다시 쓴다
        String unreadable                  // 폴더를 못 읽었으면 그 사유(이때 받을 건 전부가 같은 사유로 failed 에 있다)
) {

    /**
     * 도착한 파일.
     *
     * @param size   대조 때 확인한 크기 — 확보 때 다시 보고 달라졌으면 쓰기가 끝나지 않은 것이다
     * @param copies 다른 날짜 폴더의 같은 이름(같은 문서를 다시 넣은 것) — 성공하면 같이 지운다
     */
    public record Arrival(
            Path path,
            long size,          // 대조 때 확인한 크기 — 확보 때 다시 보고 달라졌으면 쓰기가 끝나지 않은 것이다
            String ext,
            List<Path> copies   // 다른 날짜 폴더의 같은 이름(같은 문서를 다시 넣은 것) — 성공하면 같이 지운다
    ) {

        public Arrival {
            copies = copies == null ? List.of() : List.copyOf(copies);
        }
    }

    public Reconciled {
        arrived = arrived == null ? Map.of() : java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(arrived));
        failed = failed == null ? Map.of() : java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(failed));
        waited = waited == null ? Duration.ZERO : waited;
    }

    /** 대조를 하지 않았다 — 받을 건이 없을 때 · 대조가 예기치 않게 깨졌을 때(건마다 한 번씩 본다). */
    public static Reconciled notUsed() {
        return new Reconciled(false, null, Map.of(), Map.of(), 0, 0, 0, 0, Duration.ZERO, false, false, null, null);
    }

    /** 이번 대조의 기대 목록에 있던 건인가. */
    public boolean expected(InboundKey key) {
        return arrived.containsKey(key) || failed.containsKey(key);
    }

    public Optional<Arrival> arrival(InboundKey key) {
        return Optional.ofNullable(arrived.get(key));
    }

    public Optional<String> failure(InboundKey key) {
        return Optional.ofNullable(failed.get(key));
    }

    /** 기대 건수. */
    public int expectedCount() {
        return arrived.size() + failed.size();
    }

    /** 미도착(이름이 아예 없던 건) 수. */
    public int missing() {
        return failed.size() - ambiguous - unstable;
    }

    /** 로그 · 실행 결과 한 줄 — 이름은 넣지 않는다. */
    public String summary() {
        if (!used) {
            return "대조 안 함";
        }
        if (unreadable != null) {
            return "폴더를 읽지 못함 — 받을 " + failed.size() + "건 실패 · " + unreadable;
        }
        return "기대 " + expectedCount() + " · 도착 " + arrived.size() + " · 미도착 " + missing()
                + (ambiguous > 0 ? " · 같은 이름 둘 이상 " + ambiguous : "")
                + (unstable > 0 ? " · 쓰기 안 끝남 " + unstable : "")
                + " · 대상 밖 " + extras + " · 대조 " + rounds + "회 · " + WaitBudget.human(waited)
                + (doneMarker ? " · 끝 표식 확인" : "") + (canceled ? " · 중단됨" : "");
    }
}
