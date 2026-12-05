package egovframework.unstructured.collector.common.config;

import egovframework.unstructured.collector.common.config.BoramiDbRouter;
import egovframework.unstructured.collector.common.config.BoramiDbRouter.DbTarget;
import egovframework.unstructured.collector.common.config.VoiceProperties;
import lombok.extern.log4j.Log4j2;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** 지금 조회 모드가 가리키는 DB 가 무엇인지 — H2(로컬 Mock 보라미) / PostgreSQL(개발계 borami-db) / Oracle(운영 보라미). */
@Log4j2
@Component
public class DbKindDetector {

    public enum DbKind {
        H2,          // 로컬 Mock 보라미
        POSTGRESQL,  // 개발계 borami-db
        ORACLE,      // 운영 보라미
        UNKNOWN      // 판별 불가
    }

    private final BoramiDbRouter router;
    private final VoiceProperties props;
    private final DbKind fixedKind;

    /** 대상별 마지막 연결 확인 결과 — 화면 표시용. */
    private final Map<DbTarget, Map<String, Object>> lastProbe = new ConcurrentHashMap<>();

    @org.springframework.beans.factory.annotation.Autowired
    public DbKindDetector(BoramiDbRouter router, VoiceProperties props) {
        this.router = router;
        this.props = props;
        this.fixedKind = null;
    }

    private DbKindDetector(DbKind fixed) {
        this.router = null;
        this.props = null;
        this.fixedKind = fixed;
    }

    /** 테스트용 — DB 를 열지 않고 종류를 고정한다. */
    public static DbKindDetector fixed(DbKind kind) {
        return new DbKindDetector(kind);
    }

    /** 지금 조회 모드가 가리키는 대상. */
    public DbTarget target() {
        if (fixedKind != null) {
            return fixedKind == DbKind.H2 ? DbTarget.LOCAL_H2 : DbTarget.DIRECT;
        }
        return router.currentTarget();
    }

    public DbKind kind() {
        if (fixedKind != null) {
            return fixedKind;
        }
        if (router.currentTarget() == DbTarget.LOCAL_H2) {
            return DbKind.H2;
        }
        return kindOf(props.source().directDb().url());
    }

    static DbKind kindOf(String url) {
        String lower = url == null ? "" : url.toLowerCase();
        if (lower.startsWith("jdbc:h2:")) return DbKind.H2;
        if (lower.startsWith("jdbc:postgresql:")) return DbKind.POSTGRESQL;
        if (lower.startsWith("jdbc:oracle:")) return DbKind.ORACLE;
        return DbKind.UNKNOWN;
    }

    /** 현재 대상의 JDBC URL(계정 없음) — 화면 표기용. */
    public String url() {
        if (fixedKind != null) {
            return "";
        }
        String u = router.currentTarget() == DbTarget.LOCAL_H2
                ? props.source().localH2().url() : props.source().directDb().url();
        return u == null ? "" : u.replaceAll("(?i)(password|user)=[^;&]*", "$1=***");
    }

    public boolean isH2() {
        return kind() == DbKind.H2;
    }

    public boolean isPostgres() {
        return kind() == DbKind.POSTGRESQL;
    }

    /** 시뮬레이터 행 생성·삭제는 로컬 H2·개발계 PostgreSQL 에서만 — 운영 보라미(Oracle)·판별 불가 DB 면 멈춘다. */
    public void requireSimWritable(String what) {
        DbKind k = kind();
        if (k != DbKind.H2 && k != DbKind.POSTGRESQL) {
            throw new IllegalStateException(what + " 는 로컬 H2·개발계 PostgreSQL 에서만 한다 — 지금 대상: " + label() + " (운영 원천에 쓰지 않는다)");
        }
    }

    /** 화면에 보여 줄 한 줄 — "H2 (로컬 Mock 보라미)" / "PostgreSQL (개발계 borami-db)". */
    public String label() {
        return switch (kind()) {
            case H2 -> "H2 (로컬 Mock 보라미)";
            case POSTGRESQL -> "PostgreSQL (개발계 borami-db)";
            case ORACLE -> "Oracle (실 보라미)";
            default -> "알 수 없는 DB";
        };
    }

    /** 현재 대상에 실제로 붙어 본다 — 시뮬레이터 [DB 연결 확인] 과 드롭다운 전환 직후. */
    public Map<String, Object> probe() {
        Map<String, Object> out = new LinkedHashMap<>();
        DbTarget t = target();
        out.put("target", t.name());
        out.put("kind", kind().name());
        out.put("label", label());
        out.put("url", url());
        if (fixedKind != null) {
            out.put("reachable", true);
            return out;
        }
        long t0 = System.currentTimeMillis();
        DataSource ds = router.dataSourceOf(t);
        if (ds == null) {
            out.put("reachable", false);
            out.put("error", "H2 모의 보라미 없음 — voice.source.mode=MOCK 으로 떴을 때만 만든다");
            return out;
        }
        try (Connection c = ds.getConnection()) {
            out.put("reachable", c.isValid(2));
            out.put("product", c.getMetaData().getDatabaseProductName() + " " + c.getMetaData().getDatabaseProductVersion());
        } catch (Exception e) {
            out.put("reachable", false);
            out.put("error", rootMessage(e));
            log.warn("[DB] 연결 확인 실패 — {} ({})", t, rootMessage(e));
        }
        out.put("elapsedMs", System.currentTimeMillis() - t0);
        out.put("checkedAt", java.time.LocalDateTime.now().withNano(0).toString());
        lastProbe.put(t, out);
        return out;
    }

    /** 마지막 연결 확인 결과(없으면 null) — 상태 조회가 커넥션을 열지 않게 하려는 캐시. */
    public Map<String, Object> lastProbe() {
        return fixedKind != null ? null : lastProbe.get(router.currentTarget());
    }

    private static String rootMessage(Throwable t) {
        Throwable cur = t;
        while (cur.getCause() != null && cur.getCause() != cur) {
            cur = cur.getCause();
        }
        String m = cur.getMessage();
        return m == null ? cur.getClass().getSimpleName() : m.replaceAll("\\s+", " ").trim();
    }
}
