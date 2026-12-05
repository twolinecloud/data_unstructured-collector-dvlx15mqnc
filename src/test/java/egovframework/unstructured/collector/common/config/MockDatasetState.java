package egovframework.unstructured.collector.common.config;

import lombok.extern.log4j.Log4j2;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/** Mock 데이터셋 규모 — 시연 기본은 12건, 대용량 부하 시험 때만 올린다. */
@Log4j2
@Component
public class MockDatasetState {

    /** 이 건수를 넘으면 대량 모드로 보고 파일을 짧게 만든다. */
    private static final int BULK_THRESHOLD = 200;

    public static final int DEFAULT_DAILY_MEET = 5;
    public static final int DEFAULT_DAILY_PHONE = 5;
    public static final int DEFAULT_PERIODIC_MEET = 2;
    public static final int DEFAULT_PERIODIC_PHONE = 2;
    private static final int MAX_PER_KIND = 50_000;

    /** 일배치용 — 대용량 시험 때 올리는 값. */
    private volatile int meetCount = DEFAULT_DAILY_MEET;
    private volatile int phoneCount = DEFAULT_DAILY_PHONE;
    /** 주기배치용 — 고정 2·2. 시연에서 "접견만/전화만 실행" 이 이 건을 집는다. */
    private volatile int periodicMeet = DEFAULT_PERIODIC_MEET;
    private volatile int periodicPhone = DEFAULT_PERIODIC_PHONE;

    /** 일배치용 접견 건수. */
    public int meetCount() {
        return meetCount;
    }

    /** 일배치용 전화 건수. */
    public int phoneCount() {
        return phoneCount;
    }

    public int periodicMeet() {
        return periodicMeet;
    }

    public int periodicPhone() {
        return periodicPhone;
    }

    /** 일배치 + 주기배치 전체 건수. */
    public int total() {
        return meetCount + phoneCount + periodicMeet + periodicPhone;
    }

    /** 대량 모드인가 — Mock 파일 길이를 줄일지 판단한다. */
    public boolean isBulk() {
        return total() > BULK_THRESHOLD;
    }

    /** Mock 이 만들 WAV 길이(초). */
    public int wavSeconds() {
        return isBulk() ? 1 : 2;
    }

    /** 일배치용 규모를 바꾼다(대용량 시험). */
    public void set(int meet, int phone) {
        validate("meet", meet);
        validate("phone", phone);
        this.meetCount = meet;
        this.phoneCount = phone;
        log.info("[MockDataset] 규모 변경 — 일배치 접견 {}건 · 전화 {}건 (+주기 {}·{}) (대량모드={}, wav={}초)",
                meet, phone, periodicMeet, periodicPhone, isBulk(), wavSeconds());
    }

    /** 시연 기본(일배치 5·5 + 주기 2·2 = 14건)으로 되돌린다. */
    public void reset() {
        this.periodicMeet = DEFAULT_PERIODIC_MEET;
        this.periodicPhone = DEFAULT_PERIODIC_PHONE;
        set(DEFAULT_DAILY_MEET, DEFAULT_DAILY_PHONE);
    }

    public Map<String, Object> snapshot() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("meetCount", meetCount);
        m.put("phoneCount", phoneCount);
        m.put("periodicMeet", periodicMeet);
        m.put("periodicPhone", periodicPhone);
        m.put("total", total());
        m.put("bulk", isBulk());
        m.put("wavSeconds", wavSeconds());
        return m;
    }

    private void validate(String name, int n) {
        if (n < 0) {
            throw new IllegalArgumentException(name + " 건수는 음수일 수 없다: " + n);
        }
        if (n > MAX_PER_KIND) {
            throw new IllegalArgumentException(
                    "%s 건수가 상한을 넘는다: %d (최대 %d)".formatted(name, n, MAX_PER_KIND));
        }
    }
}
