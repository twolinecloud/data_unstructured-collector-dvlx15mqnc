package egovframework.unstructured.collector.common.config;

import egovframework.unstructured.collector.batch.UserFacingRejection;
import lombok.extern.log4j.Log4j2;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

import java.util.Arrays;

/** 개발 · 로컬이 아닌 프로필(운영)에서 시험 실행 · 시험용 조건을 막는다 — {@link MockApiBlockFilter} 와 같은 기준(모르는 프로필도 막음). */
@Log4j2
@Component
public class TestRunGuard {

    /** 화면 안내(400 message) — 공백 포함 60자 이내. */
    public static final String MSG = "운영 환경에서는 시험 실행 · 시험용 옵션을 쓸 수 없습니다.";

    private final boolean blocked;

    @Autowired
    public TestRunGuard(Environment env) {
        this(!env.acceptsProfiles(Profiles.of("dev", "local")));
        if (blocked) {
            log.info("[운영 보호] 시험 실행 · 시험용 조건 차단 — 프로필 {}", Arrays.toString(env.getActiveProfiles()));
        }
    }

    private TestRunGuard(boolean blocked) {
        this.blocked = blocked;
    }

    /** 단위 시험용 — 막지 않음(개발 · 로컬). */
    public static TestRunGuard allowAll() {
        return new TestRunGuard(false);
    }

    /** 단위 시험용 — 막음(운영). */
    public static TestRunGuard blockAll() {
        return new TestRunGuard(true);
    }

    /** 운영이면 true. */
    public boolean blocked() {
        return blocked;
    }

    /** 운영에서 시험 실행이면 거절한다 — 화면엔 짧은 안내, 사유는 로그에. */
    public void requireNotTest(boolean test, String detail) {
        if (blocked && test) {
            reject(detail);
        }
    }

    /** 거절한다(400) — 사유는 로그에만. */
    public void reject(String detail) {
        log.warn("[운영 보호] 시험 실행 거절 — {}", detail);
        throw new UserFacingRejection(MSG, "시험 실행 거절(운영) — " + detail);
    }
}
