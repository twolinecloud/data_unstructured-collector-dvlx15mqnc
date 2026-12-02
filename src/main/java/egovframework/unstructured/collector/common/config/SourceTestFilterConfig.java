package egovframework.unstructured.collector.common.config;

import lombok.extern.log4j.Log4j2;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** 운영 선별 테스트 조건({@link SourceTestFilter})을 기동 때 환경 변수에서 한 번 읽는다 — 운영 프로필에서는 쓰지 않는다. */
@Log4j2
@Configuration
public class SourceTestFilterConfig {

    @Bean
    public SourceTestFilter sourceTestFilter(TestRunGuard guard) {
        return build(System.getenv(), LocalDateTime.now(), guard.blocked());
    }

    /** 운영(blocked)이면 조건 없음 — 설정된 키 이름만 경고(값은 교정번호일 수 있어 남기지 않는다). */
    static SourceTestFilter build(Map<String, String> env, LocalDateTime now, boolean blocked) {
        if (blocked) {
            List<String> keys = env.entrySet().stream()
                    .filter(e -> e.getKey() != null && e.getKey().toUpperCase(Locale.ROOT).startsWith(SourceTestFilter.PREFIX))
                    .filter(e -> e.getValue() != null && !e.getValue().isBlank())
                    .map(Map.Entry::getKey).sorted().toList();
            if (keys.isEmpty()) {
                log.info("[운영 테스트 조건] 운영 프로필 — SOURCE_TEST_* 를 쓰지 않는다(설정 없음)");
            } else {
                log.warn("[운영 테스트 조건] 운영 프로필이라 무시 — 설정된 키 {} · 기존 조회 기준으로 돈다(환경 변수에서 지울 것)", keys);
            }
            return SourceTestFilter.none();
        }
        SourceTestFilter f = SourceTestFilter.parse(env, now);
        if (f.invalid()) {
            log.error("[운영 테스트 조건] SOURCE_TEST_* 값 오류 — 보라미 조회를 하지 않는다(배치는 사유와 함께 FAIL). 오류: {} · 받은 값: {}",
                    f.errors(), f.snapshot().get("given"));
        } else if (f.active()) {
            log.warn("[운영 테스트 조건] 적용 — {} · 기존 기준으로 돌리려면 SOURCE_TEST_* 를 비우거나 지우고 재기동", f.describe());
        } else {
            log.info("[운영 테스트 조건] SOURCE_TEST_* 없음 — 기존 조회 기준으로 동작");
        }
        return f;
    }
}
