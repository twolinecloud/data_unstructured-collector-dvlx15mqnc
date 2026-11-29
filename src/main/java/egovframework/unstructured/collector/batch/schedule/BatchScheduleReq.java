package egovframework.unstructured.collector.batch.schedule;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** 스케줄 즉시 반영 요청 본문 — admin-api {@code ScheduleRefreshRequest} · data-collector {@code BatchScheduleReq} 와 같은 필드. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record BatchScheduleReq(String dataTypeCd, String activeYn, String execSchedTypeCd, String schedVal) {

    /** 그대로 적용할 수 있는 본문인가. */
    public boolean hasSchedule() {
        if (dataTypeCd == null || activeYn == null || execSchedTypeCd == null) {
            return false;
        }
        return schedVal != null || !"Y".equalsIgnoreCase(activeYn);
    }

    public BatchSchedule toSchedule() {
        return new BatchSchedule(dataTypeCd, activeYn, execSchedTypeCd, schedVal);
    }
}
