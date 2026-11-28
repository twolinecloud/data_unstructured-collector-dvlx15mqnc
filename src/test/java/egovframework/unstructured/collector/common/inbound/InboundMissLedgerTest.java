package egovframework.unstructured.collector.common.inbound;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 사진 미도착 장부(2-4 · 2-5) — (가)/(나) 두 무리 가르기 · 며칠째 없는 건 묶기. DOC_ID 만 적고, 못 읽으면 빈 장부로 시작한다.
 */
class InboundMissLedgerTest {

    @TempDir
    Path tmp;

    private final FakeTime clock = new FakeTime(LocalDateTime.of(2026, 11, 29, 3, 30));

    private Path file() {
        return tmp.resolve("work/inbound/photo-missing.tsv");
    }

    @Test
    @DisplayName("적고 · 쓰고 · 다시 읽는다 — 폴더가 없으면 만든다 · 임시 파일은 남지 않는다 · 교정번호 없이 DOC_ID 만")
    void roundTrip() throws IOException {
        InboundMissLedger l = InboundMissLedger.load(file(), clock);
        assertThat(l.size()).isZero();
        l.missed("DOCA");
        l.missed("DOCB");

        assertThat(l.save()).isTrue();
        InboundMissLedger again = InboundMissLedger.load(file(), clock);

        assertThat(again.contains("DOCA")).isTrue();
        assertThat(again.contains(" DOCB ")).as("앞뒤 공백은 무시").isTrue();
        assertThat(again.contains("DOCC")).isFalse();
        assertThat(again.get("DOCA")).hasValueSatisfying(e -> {
            assertThat(e.first()).isEqualTo(LocalDate.of(2026, 11, 29));
            assertThat(e.days()).isEqualTo(1);
        });
        assertThat(file().resolveSibling("photo-missing.tsv.tmp")).doesNotExist();
        List<String> lines = Files.readAllLines(file(), StandardCharsets.UTF_8);
        assertThat(lines.get(0)).startsWith("#");
        assertThat(lines.subList(1, lines.size())).containsExactly("DOCA\t20261129\t20261129\t1", "DOCB\t20261129\t20261129\t1");
    }

    @Test
    @DisplayName("연속 일수 — 같은 날 두 번은 하루 · 다음 날이면 +1 · 하루라도 비면 다시 1")
    void streakCounting() {
        InboundMissLedger l = InboundMissLedger.load(file(), clock);
        assertThat(l.missed("DOCA").days()).isEqualTo(1);
        assertThat(l.missed("DOCA").days()).as("같은 날(주기 배치 · 재실행)").isEqualTo(1);
        clock.sleep(Duration.ofDays(1));
        assertThat(l.missed("DOCA").days()).isEqualTo(2);
        clock.sleep(Duration.ofDays(1));
        InboundMissLedger.Entry third = l.missed("DOCA");
        assertThat(third.days()).isEqualTo(3);
        assertThat(third.first()).isEqualTo(LocalDate.of(2026, 11, 29));
        clock.sleep(Duration.ofDays(2));
        InboundMissLedger.Entry reset = l.missed("DOCA");
        assertThat(reset.days()).as("하루 비었다 — 오늘부터 다시").isEqualTo(1);
        assertThat(reset.first()).isEqualTo(LocalDate.of(2026, 12, 3));
        assertThat(l.missed(null)).isNull();
        assertThat(l.missed(" ")).isNull();
    }

    @Test
    @DisplayName("며칠째 없는 건 — 이번에 없던 건 중 연속 N일 이상만 · 도착하면 장부에서 빠진다")
    void streaksAndArrival() {
        InboundMissLedger l = InboundMissLedger.load(file(), clock);
        l.missed("DOCA");
        l.missed("DOCB");
        clock.sleep(Duration.ofDays(1));
        l.missed("DOCA");
        clock.sleep(Duration.ofDays(1));
        l.missed("DOCA");
        l.missed("DOCC");

        assertThat(l.streaks(List.of("DOCA", "DOCC"), 3)).extracting(InboundMissLedger.Entry::docId).containsExactly("DOCA");
        assertThat(l.streaks(List.of("DOCB"), 1)).as("이번에 없던 건만 넘긴다 — 넘긴 것 기준").hasSize(1);

        l.arrived("DOCA");
        assertThat(l.contains("DOCA")).isFalse();
        assertThat(l.size()).isEqualTo(2);
    }

    @Test
    @DisplayName("정리 — 마지막으로 없던 날이 오래된 줄(대상에서 빠진 건)을 지운다")
    void prune() {
        InboundMissLedger l = InboundMissLedger.load(file(), clock);
        l.missed("OLD");
        clock.sleep(Duration.ofDays(10));
        l.missed("NEW");

        assertThat(l.prune(7)).isEqualTo(1);
        assertThat(l.contains("OLD")).isFalse();
        assertThat(l.contains("NEW")).isTrue();
    }

    @Test
    @DisplayName("깨진 줄은 빼고 읽는다 · 다음 쓰기에서 정리된다 — 장부를 못 읽어도 배치는 멈추지 않는다")
    void brokenLinesSkipped() throws IOException {
        Files.createDirectories(file().getParent());
        Files.write(file(), List.of("# 머리말", "DOCA\t20261128\t20261128\t1", "깨진 줄", "DOCB\t2026-11-28\t20261128\t1",
                "DOCC\t20261127\t20261128\tx", "", "DOCD\t20261127\t20261128\t2"), StandardCharsets.UTF_8);

        InboundMissLedger l = InboundMissLedger.load(file(), clock);

        assertThat(l.size()).isEqualTo(2);
        assertThat(l.get("DOCD")).hasValueSatisfying(e -> assertThat(e.days()).isEqualTo(2));
        assertThat(l.missed("DOCA").days()).as("어제 없던 건이 오늘도 없다").isEqualTo(2);
        assertThat(l.save()).isTrue();
        assertThat(Files.readAllLines(file(), StandardCharsets.UTF_8)).hasSize(3);
    }
}
