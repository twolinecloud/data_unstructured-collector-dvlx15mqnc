package egovframework.unstructured.collector.common.inbound;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 동기화 폴더 상태 한 장(2-6 · 계획서 2.3.5) — 정리기와 같은 범위(루트 · 날짜 폴더 바로 아래)만 세고, 파일 이름은 내보내지 않는다.
 */
class InboundFolderStatusTest {

    @TempDir
    Path tmp;

    private final FakeTime clock = new FakeTime(LocalDateTime.of(2026, 11, 29, 3, 30));

    private Path put(Path root, String rel, Duration age) throws IOException {
        Path p = root.resolve(rel);
        Files.createDirectories(p.getParent());
        Files.write(p, new byte[]{1, 2, 3, 4});
        Files.setLastModifiedTime(p, FileTime.from(clock.instant().minus(age)));
        return p;
    }

    @Test
    @DisplayName("루트 · 날짜 폴더 파일만 센다 · 최근 날짜 폴더 · 가장 오래된 나이 · 이름은 없다")
    void countsRootAndDateDirsOnly() throws IOException {
        Path root = Files.createDirectories(tmp.resolve("esb/photo"));
        put(root, "ROOTDOC.jpg", Duration.ofHours(5));
        put(root, "20261128/DOCA.jpg", Duration.ofDays(1));
        put(root, "20261129/DOCB.jpg", Duration.ofHours(1));
        put(root, "20261129/DOCC.jpg.tmp", Duration.ofMinutes(1));
        put(root, "keep/IGNORED.jpg", Duration.ofDays(30));
        put(root, "20261120/sub/NESTED.jpg", Duration.ofDays(30));

        Map<String, Object> m = InboundFolderStatus.describe(root, clock);

        assertThat(m.get("readable")).isEqualTo(true);
        assertThat(m.get("files")).as("루트 1 + 날짜 폴더 3(쓰는 중 이름 포함) · 하위 폴더 안은 세지 않는다").isEqualTo(4);
        assertThat(m.get("bytes")).isEqualTo(16L);
        assertThat(m.get("dateDirs")).isEqualTo(3);
        assertThat(m.get("latestDateDir")).isEqualTo("20261129");
        assertThat(m.get("oldestFileAgeHours")).isEqualTo(24L);
        assertThat(m.toString()).doesNotContain("DOCA").doesNotContain("ROOTDOC").doesNotContain("IGNORED");
        assertThat(InboundFolderStatus.line(m)).isEqualTo("파일 4개 · 최근 날짜 폴더 20261129 · 가장 오래된 24시간");
    }

    @Test
    @DisplayName("빈 폴더 · 없는 폴더 · 잘못된 경로 — 예외 없이 상태로 싣는다")
    void emptyMissingInvalid() throws IOException {
        Path empty = Files.createDirectories(tmp.resolve("empty"));

        Map<String, Object> e = InboundFolderStatus.describe(empty, clock);
        assertThat(e.get("files")).isEqualTo(0);
        assertThat(e.get("oldestFileAgeHours")).isNull();
        assertThat(InboundFolderStatus.line(e)).isEqualTo("파일 0개");

        Map<String, Object> missing = InboundFolderStatus.describe(tmp.resolve("nope").toString(), clock);
        assertThat(missing.get("readable")).isEqualTo(false);
        assertThat(InboundFolderStatus.line(missing)).isEqualTo("읽을 수 없음 — 폴더가 없다");

        assertThat(InboundFolderStatus.describe((String) null, clock).get("readable")).isEqualTo(false);
        assertThat(InboundFolderStatus.describe("bad\u0000path", clock).get("reason")).isEqualTo("경로가 잘못됐다");
    }

    @Test
    @DisplayName("나이 표시 — 이틀 미만은 시간, 그 위는 일")
    void humanAge() {
        assertThat(InboundFolderStatus.humanAge(0)).isEqualTo("0시간");
        assertThat(InboundFolderStatus.humanAge(47)).isEqualTo("47시간");
        assertThat(InboundFolderStatus.humanAge(48)).isEqualTo("2일");
        assertThat(InboundFolderStatus.humanAge(24 * 9 + 5)).isEqualTo("9일");
    }
}
