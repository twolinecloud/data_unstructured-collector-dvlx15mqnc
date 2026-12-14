package egovframework.unstructured.collector.common.config;

/**
 * 테스트 전용 보라미 원천 DB 설정.
 * 운영 코드에는 H2 가 없다 — 테스트만 DIRECT_JDBC 경로에 이 H2 URL 을 꽂아 쓴다.
 * 스키마·데이터는 {@link BoramiTestDbInitializer} 가 기동 시 올린다.
 */
public final class BoramiTestDb {

    public static final String URL = "jdbc:h2:mem:borami;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE";
    public static final String USER = "sa";

    private BoramiTestDb() {
    }
}
