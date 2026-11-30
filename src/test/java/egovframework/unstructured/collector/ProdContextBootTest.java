package egovframework.unstructured.collector;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

// 임시 점검용 — prod 프로파일로 빈 구성이 끝까지 뜨는지만 본다(DB 는 H2 로 대체)
@SpringBootTest(properties = {
        "DB_URL=jdbc:h2:mem:prodboot;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "DB_USER=sa",
        "DB_PASSWORD=",
        "LOG_COLLECTOR_BASE_URL=http://localhost:1/logc",
        "voice.dirs.base-dir=${java.io.tmpdir}/prodboot-root",
        "image.admin-db.url=jdbc:h2:mem:prodboot-admin;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "image.admin-db.username=sa",
        "image.admin-db.password=",
        "spring.task.scheduling.enabled=false"
})
@ActiveProfiles("prod")
class ProdContextBootTest {

    @Autowired
    ApplicationContext ctx;

    @Test
    void prodContextLoads() {
        assertThat(ctx.getEnvironment().getActiveProfiles()).containsExactly("prod");
    }
}
