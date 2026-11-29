package egovframework.unstructured.collector.batch;

import java.util.Map;

/** 파드 간 배치 실행 잠금 — 스케줄 · 바로 실행 · 긴급 재처리가 파드가 여럿이어도 한 번에 하나만 돌게 한다. */
public interface BatchLock {

    /** 잠금을 쓰지 않는다 — 로컬 H2 · 테스트. 늘 잡힌다. */
    BatchLock NONE = new BatchLock() {
        @Override
        public Held tryAcquire() {
            return () -> { };
        }

        @Override
        public Map<String, Object> describe() {
            return Map.of("enabled", false);
        }
    };

    /** 잠금을 잡아 본다 — 기다리지 않는다. */
    Held tryAcquire();

    /** 상태 화면용 — 켜짐 여부 · 키 · 대상. */
    Map<String, Object> describe();

    /** 잡은 잠금 — {@link #close()} 로 푼다. 여러 번 닫아도 된다. */
    @FunctionalInterface
    interface Held extends AutoCloseable {
        @Override
        void close();
    }
}
