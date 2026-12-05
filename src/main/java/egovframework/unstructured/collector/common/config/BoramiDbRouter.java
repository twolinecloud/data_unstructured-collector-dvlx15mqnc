package egovframework.unstructured.collector.common.config;

import lombok.extern.log4j.Log4j2;
import org.springframework.jdbc.datasource.lookup.AbstractRoutingDataSource;

import javax.sql.DataSource;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;

/** 보라미 조회 DataSource 라우터 — 드롭다운(조회 모드)이 곧 어느 DB 에 붙는지를 정한다. */
@Log4j2
public class BoramiDbRouter extends AbstractRoutingDataSource {

    public enum DbTarget {
        LOCAL_H2,  // 인메모리 H2 Mock 보라미 — voice.source.mode=MOCK 으로 떴을 때만 있다
        DIRECT     // 개발계 DB 직접 연결
    }

    private static final ThreadLocal<DbTarget> OVERRIDE = new ThreadLocal<>();

    private final VoiceModeState modeState;

    /** h2 는 비어 있을 수 있다(MOCK 아님) — 그때 LOCAL_H2 를 찾는 조회는 원천 DB 로 새지 않고 실패한다. */
    public BoramiDbRouter(VoiceModeState modeState, DataSource h2, DataSource direct) {
        this.modeState = modeState;
        Map<Object, Object> targets = new HashMap<>();
        targets.put(DbTarget.DIRECT, direct);
        if (h2 != null) {
            targets.put(DbTarget.LOCAL_H2, h2);
        }
        setTargetDataSources(targets);
        setDefaultTargetDataSource(h2 != null ? h2 : direct);
        // 기동 시 DB 에 붙어 보지 않는다 — 개발계 DB 는 포트포워딩이 없으면 닿지 않는다
        setLenientFallback(h2 != null);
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

    /** 특정 대상의 실제 DataSource(진단·연결 확인용) — H2 모의 보라미가 없으면 LOCAL_H2 는 null. */
    public DataSource dataSourceOf(DbTarget target) {
        return (DataSource) getResolvedDataSources().get(target);
    }
}
