package egovframework.unstructured.collector.common.config;

import lombok.extern.log4j.Log4j2;
import org.springframework.jdbc.datasource.lookup.AbstractRoutingDataSource;

import javax.sql.DataSource;
import java.util.Map;
import java.util.function.Supplier;

/** 보라미 조회 DataSource 라우터 — 드롭다운(조회 모드)이 곧 어느 DB 에 붙는지를 정한다. */
@Log4j2
public class BoramiDbRouter extends AbstractRoutingDataSource {

    public enum DbTarget {
        LOCAL_H2,  // 인메모리 H2 Mock 보라미
        DIRECT     // 개발계 DB 직접 연결
    }

    private static final ThreadLocal<DbTarget> OVERRIDE = new ThreadLocal<>();

    private final VoiceModeState modeState;

    public BoramiDbRouter(VoiceModeState modeState, DataSource h2, DataSource direct) {
        this.modeState = modeState;
        setTargetDataSources(Map.of(DbTarget.LOCAL_H2, h2, DbTarget.DIRECT, direct));
        setDefaultTargetDataSource(h2);
        // 기동 시 두 DB 에 붙어 보지 않는다 — 개발계 DB 는 포트포워딩이 없으면 닿지 않는다
        setLenientFallback(true);
        afterPropertiesSet();
    }

    /** 지금 조회 모드가 가리키는 DB. */
    public DbTarget currentTarget() {
        DbTarget o = OVERRIDE.get();
        if (o != null) {
            return o;
        }
        return modeState.source() == VoiceProperties.SourceMode.DIRECT_JDBC ? DbTarget.DIRECT : DbTarget.LOCAL_H2;
    }

    @Override
    protected Object determineCurrentLookupKey() {
        return currentTarget();
    }

    /** 이 스레드에서 잠깐 특정 DB 로 고정하고 실행한다(기동 시 H2 시딩 등). */
    public <T> T withTarget(DbTarget target, Supplier<T> body) {
        DbTarget before = OVERRIDE.get();
        OVERRIDE.set(target);
        try {
            return body.get();
        } finally {
            if (before == null) {
                OVERRIDE.remove();
            } else {
                OVERRIDE.set(before);
            }
        }
    }

    /** 특정 대상의 실제 DataSource(진단·연결 확인용). */
    public DataSource dataSourceOf(DbTarget target) {
        return (DataSource) getResolvedDataSources().get(target);
    }
}
