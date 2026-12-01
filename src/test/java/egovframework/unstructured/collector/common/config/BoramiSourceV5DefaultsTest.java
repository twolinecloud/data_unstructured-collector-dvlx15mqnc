package egovframework.unstructured.collector.common.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.bind.PropertySourcesPlaceholdersResolver;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.io.FileSystemResource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 수집쿼리 v5 · 운영 원천 기본값 — 코드({@code @DefaultValue}) · application.yml · application-prod.yml 이 같은 값을 가리키는지(환경 변수는 보지 않는다). */
class BoramiSourceV5DefaultsTest {

    private static final Path BASE = Path.of("src/main/resources/application.yml");
    private static final Path PROD = Path.of("src/main/resources/application-prod.yml");

    @Test
    @DisplayName("접견구분 1·4·5·7 · 통화 응답여부 'Y' · 풀 사용(개발계) — 코드 기본값과 yml 기본값이 같다")
    void v5Defaults() throws IOException {
        VoiceProperties code = new Binder(new MapConfigurationPropertySource(Map.of())).bindOrCreate("voice", VoiceProperties.class);
        VoiceProperties yml = bind(BASE);
        for (VoiceProperties p : List.of(code, yml)) {
            assertThat(p.batch().adncSeCd()).as("변호인 2·돌봄 12 제외").containsExactly("1", "4", "5", "7");
            assertThat(p.source().flag().respondedYes()).isEqualTo("Y");
            assertThat(p.source().directDb().pooled()).as("개발계·로컬은 Hikari 그대로").isTrue();
        }
    }

    @Test
    @DisplayName("운영 — 원천은 DB 프록시 직접 조회 · 풀 없이 동시 2 · 스키마 im·re·sm·ir · 공통파일은 실 스키마(REAL)")
    void prodSource() throws IOException {
        VoiceProperties.Source s = bind(PROD, BASE).source();
        assertThat(s.mode()).as("ESB_HTTP2DB 는 접견·전화 미구현").isEqualTo(VoiceProperties.SourceMode.DIRECT_JDBC);
        assertThat(s.directDb().pooled()).isFalse();
        assertThat(s.directDb().maxPoolSize()).isEqualTo(2);
        assertThat(s.directDb().driverClassName()).isEqualTo("oracle.jdbc.OracleDriver");
        assertThat(s.directDb().url()).as("주소는 env 로만 — 레포에 없다").isEqualTo("${DB_URL}");
        assertThat(List.of(s.schema().imsc(), s.schema().rerd(), s.schema().smsm(), s.schema().irim()))
                .containsExactly("im", "re", "sm", "ir");
        assertThat(s.xvarmMode()).isEqualTo(VoiceProperties.XvarmMode.REAL);
        assertThat(s.xvarmJoin()).isEqualTo(VoiceProperties.XvarmJoin.NONE);
    }

    @Test
    @DisplayName("시뮬레이터 쓰기 — 로컬 H2·개발계 PostgreSQL 만 허용 · 운영 보라미(Oracle)·판별 불가 DB 는 거부")
    void simWriteGuard() {
        DbKindDetector.fixed(DbKindDetector.DbKind.H2).requireSimWritable("시험");
        DbKindDetector.fixed(DbKindDetector.DbKind.POSTGRESQL).requireSimWritable("시험");
        for (DbKindDetector.DbKind k : List.of(DbKindDetector.DbKind.ORACLE, DbKindDetector.DbKind.UNKNOWN)) {
            assertThatThrownBy(() -> DbKindDetector.fixed(k).requireSimWritable("시험"))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("운영 원천에 쓰지 않는다");
        }
    }

    /** 앞 파일이 이긴다(프로필 yml → 기본 yml 순). */
    private static VoiceProperties bind(Path... files) throws IOException {
        MutablePropertySources sources = new MutablePropertySources();
        for (Path f : files) {
            assertThat(Files.isRegularFile(f)).as("작업 폴더가 레포 뿌리여야 한다 — " + f.toAbsolutePath()).isTrue();
            new YamlPropertySourceLoader().load(f.getFileName().toString(), new FileSystemResource(f)).forEach(sources::addLast);
        }
        return new Binder(ConfigurationPropertySources.from(sources), new PropertySourcesPlaceholdersResolver(sources))
                .bindOrCreate("voice", VoiceProperties.class);
    }
}
