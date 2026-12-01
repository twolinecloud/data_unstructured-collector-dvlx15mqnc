package egovframework.unstructured.collector.common.config;

import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.util.StringUtils;

import javax.sql.DataSource;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.util.Properties;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** 풀 없는 원천 DataSource — 조회마다 새로 연결하고 close 하면 바로 끊는다 · 동시 연결 수만 막는다(운영 DB 프록시 · 11-16 회의). */
public class LimitedDriverDataSource extends DelegatingDataSource {

    /** 자리가 날 때까지 기다리는 한도 — Hikari 기본 연결 대기와 같은 30초. */
    static final long DEFAULT_WAIT_MS = 30_000L;

    private final int max;
    private final long waitMs;
    private final Semaphore permits;

    public LimitedDriverDataSource(DataSource target, int max, long waitMs) {
        super(target);
        this.max = Math.max(1, max);
        this.waitMs = Math.max(0L, waitMs);
        this.permits = new Semaphore(this.max, true);
    }

    /** 설정으로 만든다 — 드라이버 연결 시한은 DB 종류별 속성으로 준다(Oracle ms · PostgreSQL 초). */
    public static LimitedDriverDataSource of(VoiceProperties.DirectDb d) {
        DriverManagerDataSource raw = new DriverManagerDataSource();
        if (StringUtils.hasText(d.driverClassName())) {
            raw.setDriverClassName(d.driverClassName());
        }
        raw.setUrl(d.url());
        raw.setUsername(d.username());
        raw.setPassword(d.password());
        raw.setConnectionProperties(connectTimeoutProps(d.url(), d.connectTimeoutMs()));
        return new LimitedDriverDataSource(raw, d.maxPoolSize(), Math.max(DEFAULT_WAIT_MS, d.connectTimeoutMs()));
    }

    static Properties connectTimeoutProps(String url, long connectTimeoutMs) {
        Properties p = new Properties();
        String u = url == null ? "" : url.toLowerCase();
        long ms = Math.max(250L, connectTimeoutMs);
        if (u.startsWith("jdbc:oracle:")) {
            p.setProperty("oracle.net.CONNECT_TIMEOUT", String.valueOf(ms));
        } else if (u.startsWith("jdbc:postgresql:")) {
            p.setProperty("connectTimeout", String.valueOf(Math.max(1L, (ms + 999) / 1000)));
        }
        return p;
    }

    public int maxConcurrent() {
        return max;
    }

    /** 지금 열려 있는 연결 수. */
    public int inUse() {
        return max - permits.availablePermits();
    }

    @Override
    public Connection getConnection() throws SQLException {
        acquire();
        try {
            return wrap(obtainTargetDataSource().getConnection());
        } catch (SQLException | RuntimeException | Error e) {
            permits.release();
            throw e;
        }
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        acquire();
        try {
            return wrap(obtainTargetDataSource().getConnection(username, password));
        } catch (SQLException | RuntimeException | Error e) {
            permits.release();
            throw e;
        }
    }

    private void acquire() throws SQLException {
        try {
            if (!permits.tryAcquire(waitMs, TimeUnit.MILLISECONDS)) {
                throw new SQLTransientConnectionException(
                        "원천 DB 동시 연결 한도 " + max + " — " + waitMs + "ms 안에 자리가 나지 않았다");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SQLTransientConnectionException("원천 DB 연결 대기 중 인터럽트", e);
        }
    }

    /** close 때 실제 연결을 끊고 자리를 한 번만 돌려준다. */
    private Connection wrap(Connection raw) {
        AtomicBoolean released = new AtomicBoolean();
        InvocationHandler h = (proxy, m, args) -> switch (m.getName()) {
            case "close" -> {
                try {
                    raw.close();
                } finally {
                    if (released.compareAndSet(false, true)) {
                        permits.release();
                    }
                }
                yield null;
            }
            case "equals" -> proxy == args[0];
            case "hashCode" -> System.identityHashCode(proxy);
            case "toString" -> "LimitedConnection[" + raw + "]";
            default -> call(raw, m, args);
        };
        return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class}, h);
    }

    private static Object call(Object target, Method m, Object[] args) throws Throwable {
        try {
            return m.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getTargetException();
        }
    }
}
