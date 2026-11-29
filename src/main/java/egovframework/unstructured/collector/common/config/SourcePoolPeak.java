package egovframework.unstructured.collector.common.config;

import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.HikariPoolMXBean;
import org.springframework.stereotype.Component;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/** 원천(보라미) DB 풀의 동시 사용 연결 최고치 — 폴링 없이 잰다. */
@Component
public class SourcePoolPeak {

    private int peak;
    private String pool;
    /** 풀 이름 → 이번 측정의 풀별 지표. */
    private final Map<String, PoolStat> byPool = new LinkedHashMap<>();

    private static final class PoolStat {
        int peak;
        int waitingPeak;
        long borrows;
        long maxWaitNanos;
        int max;
    }
    /** 이 서비스의 원천 풀들 — 시험이 끝난 뒤 연결이 모두 돌아왔는지 본다. */
    private final List<Metered> pools = new CopyOnWriteArrayList<>();

    /** 계측용 Hikari 풀 생성 — 빌릴 때마다 사용 중 수를 적고 시험 뒤 반납 현황에도 잡힌다(Admin DB 풀이 쓴다). */
    public HikariDataSource newPool() {
        return new Metered(this);
    }

    /** 새로 잰다. */
    public synchronized void reset() {
        peak = 0;
        pool = null;
        byPool.clear();
    }

    synchronized void observe(String poolName, int active, int waiting, long waitNanos, int max) {
        if (active > peak) {
            peak = active;
            pool = poolName;
        }
        PoolStat s = byPool.computeIfAbsent(String.valueOf(poolName), k -> new PoolStat());
        s.peak = Math.max(s.peak, active);
        s.waitingPeak = Math.max(s.waitingPeak, waiting);
        s.maxWaitNanos = Math.max(s.maxWaitNanos, waitNanos);
        s.max = max;
        s.borrows++;
    }

    public synchronized Map<String, Object> snapshot() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("peak", peak);
        m.put("pool", pool);
        List<Map<String, Object>> list = new ArrayList<>();
        byPool.forEach((name, s) -> {
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("pool", name);
            p.put("peak", s.peak);
            p.put("max", s.max);
            p.put("borrows", s.borrows);
            p.put("waitingPeak", s.waitingPeak);
            p.put("maxWaitMs", Math.round(s.maxWaitNanos / 100_000d) / 10d);
            list.add(p);
        });
        m.put("pools", list);
        return m;
    }

    /** 지금 풀 현황 — 시험이 끝난 직후에 읽어 빌려 간 연결이 모두 돌아왔는지 본다. */
    public Map<String, Object> state() {
        List<Map<String, Object>> list = new ArrayList<>();
        boolean returned = true;
        for (Metered p : pools) {
            HikariPoolMXBean mx = p.getHikariPoolMXBean();
            if (mx == null || mx.getTotalConnections() == 0) {
                continue;
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("pool", p.getPoolName());
            m.put("active", mx.getActiveConnections());
            m.put("idle", mx.getIdleConnections());
            m.put("total", mx.getTotalConnections());
            m.put("waiting", mx.getThreadsAwaitingConnection());
            m.put("max", p.getMaximumPoolSize());
            m.put("leakDetectionMs", p.getLeakDetectionThreshold());
            returned &= mx.getActiveConnections() == 0 && mx.getThreadsAwaitingConnection() == 0;
            list.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("returned", returned);
        out.put("pools", list);
        return out;
    }

    /** 빌릴 때마다 사용 중 연결 수를 {@link SourcePoolPeak} 에 알리는 Hikari 풀. 나머지 동작은 그대로다. */
    static final class Metered extends HikariDataSource {

        private final SourcePoolPeak peak;

        Metered(SourcePoolPeak peak) {
            this.peak = peak;
            peak.pools.add(this);
        }

        @Override
        public Connection getConnection() throws SQLException {
            HikariPoolMXBean before = getHikariPoolMXBean();
            int waiting = before == null ? 0 : before.getThreadsAwaitingConnection();
            long t0 = System.nanoTime();
            Connection c = super.getConnection();
            long waited = System.nanoTime() - t0;
            HikariPoolMXBean p = getHikariPoolMXBean();
            if (p != null) {
                peak.observe(getPoolName(), p.getActiveConnections(), Math.max(waiting, p.getThreadsAwaitingConnection()),
                        waited, getMaximumPoolSize());
            }
            return c;
        }
    }
}
