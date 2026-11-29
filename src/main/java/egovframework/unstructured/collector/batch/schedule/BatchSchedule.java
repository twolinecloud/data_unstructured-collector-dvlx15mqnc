package egovframework.unstructured.collector.batch.schedule;

/** 배치 스케줄 설정(admin-api 소유) 1건 — data-collector {@code BatchSchedule} 과 같은 필드. */
public record BatchSchedule(
        String dataTypeCd,       // 데이터 구분(C01) — 비정형은 {@code UNSTRUCTURED}
        String activeYn,         // 사용 여부(Y/N)
        String execSchedTypeCd,  // 스케줄 유형(C13) — {@code FIXED_TIME}(정기) / {@code INTERVAL_BASED}(주기)
        String schedVal          // 시각(FIXED_TIME) / 주기(INTERVAL_BASED)
) {

    public static final String FIXED_TIME = "FIXED_TIME";
    public static final String INTERVAL_BASED = "INTERVAL_BASED";

    public boolean isActive() {
        return "Y".equalsIgnoreCase(activeYn);
    }

    /** 변경 감지 키 — 셋 중 하나라도 바뀌면 트리거를 다시 건다. */
    public String spec() {
        return activeYn + "|" + execSchedTypeCd + "|" + schedVal;
    }
}
