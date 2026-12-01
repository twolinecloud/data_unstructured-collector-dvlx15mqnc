package egovframework.unstructured.collector.common.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.sql.Connection;
import java.sql.SQLTransientConnectionException;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 풀 없는 원천 DataSource — 동시 연결 상한 · close 하면 실제로 끊고 자리를 한 번만 돌려준다(운영 DB 프록시 · 11-16 회의). */
class LimitedDriverDataSourceTest {

    private static LimitedDriverDataSource h2(int max, long waitMs) {
        return new LimitedDriverDataSource(new DriverManagerDataSource("jdbc:h2:mem:limited_ds;DB_CLOSE_DELAY=-1", "sa", ""), max, waitMs);
    }

    @Test
    @DisplayName("동시 2 — 셋째는 자리가 날 때까지 기다리다 시한에 실패하고, 하나를 닫으면 바로 열린다")
    void limitsConcurrentConnections() throws Exception {
        LimitedDriverDataSource ds = h2(2, 200);
        Connection c1 = ds.getConnection();
        Connection c2 = ds.getConnection();
        assertThat(ds.inUse()).isEqualTo(2);

        long t0 = System.nanoTime();
        assertThatThrownBy(ds::getConnection).isInstanceOf(SQLTransientConnectionException.class).hasMessageContaining("동시 연결 한도 2");
        assertThat((System.nanoTime() - t0) / 1_000_000).as("시한만큼은 기다린다").isGreaterThanOrEqualTo(150);

        c1.close();
        try (Connection c3 = ds.getConnection()) {
            assertThat(c3.isValid(1)).isTrue();
        }
        c2.close();
        assertThat(ds.inUse()).isZero();
    }

    @Test
    @DisplayName("close 는 실제 연결을 끊는다(풀에 두지 않음) · 두 번 닫아도 자리는 한 번만 돌려준다")
    void closeReallyDisconnectsAndReleasesOnce() throws Exception {
        LimitedDriverDataSource ds = h2(1, 100);
        Connection c = ds.getConnection();
        Connection raw = c.unwrap(Connection.class);
        c.close();
        assertThat(raw.isClosed()).as("물리 연결이 닫혔다").isTrue();
        c.close();
        assertThat(ds.inUse()).isZero();

        Connection a = ds.getConnection();
        assertThatThrownBy(ds::getConnection).as("한도 1 — 두 번 닫았다고 자리가 둘이 되지 않는다")
                .isInstanceOf(SQLTransientConnectionException.class);
        a.close();
    }

    @Test
    @DisplayName("연결에 실패하면 자리를 돌려준다 — 실패가 쌓여 한도가 줄지 않는다")
    void releasesPermitOnConnectFailure() {
        LimitedDriverDataSource ds = new LimitedDriverDataSource(
                new DriverManagerDataSource("jdbc:nosuchdriver://x", "u", "p"), 1, 100);
        for (int i = 0; i < 3; i++) {
            assertThatThrownBy(ds::getConnection).isNotInstanceOf(SQLTransientConnectionException.class);
        }
        assertThat(ds.inUse()).isZero();
    }

    @Test
    @DisplayName("설정으로 만든다 — 동시 상한 = max-pool-size · 연결 시한은 DB 종류별 드라이버 속성(Oracle ms · PostgreSQL 초)")
    void buildsFromSettings() throws Exception {
        LimitedDriverDataSource ds = LimitedDriverDataSource.of(new VoiceProperties.DirectDb(
                "jdbc:h2:mem:limited_of;DB_CLOSE_DELAY=-1", "", "sa", "", 3000, 2, 0, 60000, false));
        assertThat(ds.maxConcurrent()).isEqualTo(2);
        try (Connection c = ds.getConnection()) {
            assertThat(c.isValid(1)).isTrue();
        }

        Properties ora = LimitedDriverDataSource.connectTimeoutProps("jdbc:oracle:thin:@//proxy:1521/BORAMI", 3000);
        assertThat(ora.getProperty("oracle.net.CONNECT_TIMEOUT")).isEqualTo("3000");
        Properties pg = LimitedDriverDataSource.connectTimeoutProps("jdbc:postgresql://db:5432/borami", 3000);
        assertThat(pg.getProperty("connectTimeout")).isEqualTo("3");
        assertThat(LimitedDriverDataSource.connectTimeoutProps("jdbc:h2:mem:x", 3000)).isEmpty();
    }
}
