package egovframework.unstructured.collector.mock;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.util.List;

/** 더미 데이터 설정 — {@code unstructured.mock.*}. */
@ConfigurationProperties(prefix = "unstructured.mock")
public record MockDataProperties(
        @DefaultValue Dashboard dashboard,
        @DefaultValue Daily daily) {

    /** @param enabled 대시보드 더미(DMY) 생성 허용. 끄면 생성 API 가 DASHBOARD 를 거절한다(초기화는 된다) */
    public record Dashboard(
            @DefaultValue("false") boolean enabled   // 대시보드 더미(DMY) 생성 허용
    ) {}

    /**
     * 일 단위 자동 생성.
     *
     * @param enabled     켜면 cron 마다 어제 날짜로 대시보드 더미를 추가한다 — 기동 시 처음 값({@link MockDataScheduler#setEnabled} 로 바뀐다)
     * @param cron        스프링 cron(초 분 시 일 월 요일) — 한국 시각
     * @param types       유형
     * @param count       유형별 건수
     * @param collectFail 유형별 COLLECT_FAIL 건수
     * @param analyzeFail 유형별 ANALYZE_FAIL 건수
     * @param sendFail    유형별 SEND_FAIL 건수
     * @param retainDays  보존 일수 — 대상일이 이보다 오래된 DMY 행 · 파일을 지운다. 0 이하면 지우지 않는다
     */
    public record Daily(
            @DefaultValue("false") boolean enabled,                               // 켜면 cron 마다 어제 날짜로 대시보드 더미를 추가한다
            @DefaultValue("0 30 1 * * *") String cron,                            // 스프링 cron(초 분 시 일 월 요일) — 한국 시각
            @DefaultValue({"PHONE", "MEET", "IMAGE"}) List<DummyDataType> types,  // 유형
            @DefaultValue("5") int count,                                         // 유형별 건수
            @DefaultValue("0") int collectFail,                                   // 유형별 COLLECT_FAIL 건수
            @DefaultValue("0") int analyzeFail,                                   // 유형별 ANALYZE_FAIL 건수
            @DefaultValue("0") int sendFail,                                      // 유형별 SEND_FAIL 건수
            @DefaultValue("7") int retainDays                                     // 보존 일수 — 대상일이 이보다 오래된 DMY 행 · 파일을 지운다
    ) {}
}
