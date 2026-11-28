package egovframework.unstructured.collector.common.inbound;

import java.time.Duration;
import java.util.Collection;
import java.util.function.BooleanSupplier;

/**
 * 배치 단위 대조 — 회의 D3 '건수 대조'(계획서 2.3.2). 폴더를 한 번 읽어 기대 목록 전체를 맞추고, 미도착이 있으면 간격마다 다시 본다.
 * 예산을 넘기면 그 건만 실패로 돌려준다. 건마다 폴링하지 않는다.
 */
public interface ArrivalReconciler {

    /**
     * @param waitKeys 예산 안에서 기다릴 건 — 접견 전부 · 사진 (가) 무리
     * @param onceKeys 한 번만 보고 없으면 바로 실패시킬 건 — 사진 (나) 무리(전에 못 받은 건 · 매일 30분씩 기다리지 않게)
     * @param budget   대기 예산 — 사진은 청크마다 같은 것을 넘긴다(배치가 같이 쓴다)
     * @param canceled 중단 요청 — 기다리는 중에도 보고 곧바로 멈춘다
     * @param listener 회차마다 진행을 알린다(화면 '대조 중 · 도착 M/N'). null 이면 알리지 않는다
     */
    Reconciled reconcile(InboundKind kind, Collection<InboundKey> waitKeys, Collection<InboundKey> onceKeys,
                         WaitBudget budget, BooleanSupplier canceled, RoundListener listener);

    default Reconciled reconcile(InboundKind kind, Collection<InboundKey> waitKeys, Collection<InboundKey> onceKeys,
                                 WaitBudget budget, BooleanSupplier canceled) {
        return reconcile(kind, waitKeys, onceKeys, budget, canceled, null);
    }

    /**
     * 화면 진행 한 줄 — '{종류} 동기화 폴더 대조 N회 · 도착 M/N · 다음 확인 5분 뒤'(접견 배치 진행 · 사진 배치 진행이 같은 문구를 쓴다).
     *
     * @param next 다음 확인까지 — 더 보지 않으면 {@link Duration#ZERO}
     */
    static String describeRound(String kindLabel, int round, int expected, int arrived, Duration next) {
        return kindLabel + " 동기화 폴더 대조 " + round + "회 · 도착 " + arrived + "/" + expected
                + (next == null || next.isZero() ? " · 대조 끝" : " · 다음 확인 " + WaitBudget.human(next) + " 뒤");
    }

    /** 회차 진행. */
    @FunctionalInterface
    interface RoundListener {
        /**
         * @param expected 기대 건수
         * @param arrived  지금까지 도착한 건수
         * @param nextIn   다음 확인까지 남은 시간 — 더 보지 않으면 {@link Duration#ZERO}
         */
        void onRound(int round, int expected, int arrived, Duration nextIn);
    }
}
