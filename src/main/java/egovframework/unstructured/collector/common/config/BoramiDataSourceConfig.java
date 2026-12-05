package egovframework.unstructured.collector.common.config;

import com.zaxxer.hikari.HikariDataSource;
import lombok.extern.log4j.Log4j2;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import javax.sql.DataSource;

/** 보라미 DataSource — 원천 DB(DIRECT_JDBC) · H2 모의 보라미(voice.source.mode=MOCK 일 때만) + 라우터. */
@Log4j2
@Configuration
public class BoramiDataSourceConfig {

    /** H2 모의 보라미 — 조회 모드가 MOCK 일 때만 만든다(운영 · 개발계 DIRECT_JDBC 에는 없다). */
    @Bean(name = "h2DataSource")
    @ConditionalOnProperty(prefix = "voice.source", name = "mode", havingValue = "MOCK", matchIfMissing = true)
    public DataSource h2DataSource(VoiceProperties props, SourcePoolPeak peak) {
        VoiceProperties.LocalH2 h2 = props.source().localH2();
        // 성능 테스트의 'Hikari 최고 연결 수' — 빌릴 때마다 사용 중 수를 한 번 읽는다. 풀 동작은 그대로다.
        HikariDataSource ds = new SourcePoolPeak.Metered(peak);
        ds.setPoolName("borami-h2");
        ds.setJdbcUrl(h2.url());
        ds.setUsername(h2.username());
        ds.setPassword(h2.password());
        ds.setMaximumPoolSize(Math.max(1, h2.maxPoolSize()));
        ds.setMinimumIdle(1);
        applyLeakDetection(ds, h2.leakDetectionThresholdMs());
        // Mock 스키마(DROP/CREATE) + 필터 검증용 행.
        ResourceDatabasePopulator populator = new ResourceDatabasePopulator(
                new ClassPathResource("schema-borami-mock.sql"), new ClassPathResource("data-borami-mock.sql"));
        populator.setSqlScriptEncoding("UTF-8");
        populator.execute(ds);
        log.info("[DB] H2 Mock 보라미 준비 — {}", h2.url());
        return ds;
    }

    @Bean(name = "directDataSource")
    public DataSource directDataSource(VoiceProperties props, SourcePoolPeak peak) {
        VoiceProperties.DirectDb d = props.source().directDb();
        if (!d.pooled()) {
            LimitedDriverDataSource limited = LimitedDriverDataSource.of(d);
            log.info("[DB] 원천 DB(DIRECT_JDBC) 대상 — {} (user={}) · 풀 없음(조회마다 연결·바로 끊음) · 동시 최대 {}", d.url(),
                    d.username(), limited.maxConcurrent());
            return limited;
        }
        HikariDataSource ds = new SourcePoolPeak.Metered(peak);
        ds.setPoolName("borami-direct");
        ds.setJdbcUrl(d.url());
        if (d.driverClassName() != null && !d.driverClassName().isBlank()) {
            ds.setDriverClassName(d.driverClassName());
        }
        ds.setUsername(d.username());
        ds.setPassword(d.password());
        ds.setMaximumPoolSize(Math.max(1, d.maxPoolSize()));
        ds.setMinimumIdle(0);
        ds.setIdleTimeout(Math.max(10_000L, d.idleTimeoutMs()));   // Hikari 최소 10초
        ds.setConnectionTimeout(Math.max(250, d.connectTimeoutMs()));
        applyLeakDetection(ds, d.leakDetectionThresholdMs());
        ds.setInitializationFailTimeout(-1);   // 기동 시 붙어 보지 않는다 — 포트포워딩 없는 로컬에서도 떠야 한다
        log.info("[DB] 개발계 DB(DIRECT_JDBC) 대상 — {} (user={}) · 풀 최대 {} · 누수 감지 {}", d.url(), d.username(),
                ds.getMaximumPoolSize(), ds.getLeakDetectionThreshold() == 0 ? "끔" : ds.getLeakDetectionThreshold() + "ms");
        return ds;
    }

    /** 연결 누수 감지 — 0 이면 끈다. Hikari 는 2초 미만을 받지 않으므로(경고 후 무시) 2초로 올린다. */
    private static void applyLeakDetection(HikariDataSource ds, long ms) {
        ds.setLeakDetectionThreshold(ms <= 0 ? 0L : Math.max(2_000L, ms));
    }

    /** 선언 타입을 {@link BoramiDbRouter} 로 둔다 — {@code DataSource} 로 두면 이 빈이 만들어지기 전에 라우터를 타입으로 찾는 빈(DbKindDetector 등)이 '없음' 으로 실패한다. */
    @Bean
    @Primary
    public BoramiDbRouter dataSource(VoiceModeState modeState,
                                 @org.springframework.beans.factory.annotation.Qualifier("h2DataSource") ObjectProvider<DataSource> h2,
                                 @org.springframework.beans.factory.annotation.Qualifier("directDataSource") DataSource direct) {
        return new BoramiDbRouter(modeState, h2.getIfAvailable(), direct);
    }
}
