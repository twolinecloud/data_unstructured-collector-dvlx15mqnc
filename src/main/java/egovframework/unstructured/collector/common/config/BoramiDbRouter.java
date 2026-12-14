package egovframework.unstructured.collector.common.config;

import lombok.extern.log4j.Log4j2;
import org.springframework.jdbc.datasource.lookup.AbstractRoutingDataSource;

import javax.sql.DataSource;
import java.util.HashMap;
import java.util.Map;

/** 보라미 조회 DataSource 라우터 — 원천 DB(DIRECT_JDBC) 하나를 가리킨다. */
@Log4j2
public class BoramiDbRouter extends AbstractRoutingDataSource {

    public enum DbTarget {
        DIRECT     // 원천 DB 직접 연결(개발계 borami-db · 운영 보라미 프록시 · 테스트 H2 URL)
    }

    public BoramiDbRouter(DataSource direct) {
        Map<Object, Object> targets = new HashMap<>();
        targets.put(DbTarget.DIRECT, direct);
        setTargetDataSources(targets);
        setDefaultTargetDataSource(direct);
        // 기동 시 DB 에 붙어 보지 않는다 — 개발계 DB 는 포트포워딩이 없으면 닿지 않는다
        afterPropertiesSet();
    }

    /** 지금 조회가 가리키는 DB — 원천은 하나뿐이다. */
    public DbTarget currentTarget() {
        return DbTarget.DIRECT;
    }

    @Override
    protected Object determineCurrentLookupKey() {
        return currentTarget();
    }

    /** 특정 대상의 실제 DataSource(진단·연결 확인용). */
    public DataSource dataSourceOf(DbTarget target) {
        return (DataSource) getResolvedDataSources().get(target);
    }
}
