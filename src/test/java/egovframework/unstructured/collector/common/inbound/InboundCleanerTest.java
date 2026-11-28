package egovframework.unstructured.collector.common.inbound;

import egovframework.unstructured.collector.common.config.VoiceProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * 동기화 폴더 정리(2-5 · 계획서 3.3 '지우기: 2.3.3 표 · DOC_ID 공유 · 보관 기간 청소 · 삭제 실패는 경고만').
 * 끝난 건은 그 이름의 파일을 모두(다른 날짜 폴더 사본까지) 지우고, 보관 기간 청소는 폴더 날짜와 수정 시각이 둘 다 지났을 때만 지운다.
 */
class InboundCleanerTest {

    @TempDir
    Path tmp;

    /** 2026-11-29 03:30 KST — 보관 7일이면 11-22 앞 날짜 폴더 · 11-22 03:30 앞 수정 시각이 '오래됨'. */
    private final FakeTime clock = new FakeTime(LocalDateTime.of(2026, 11, 29, 3, 30));
    private Path meet;

    @BeforeEach
    void setUp() throws IOException {
        meet = Files.createDirectories(tmp.resolve("esb/meet"));
        Files.createDirectories(tmp.resolve("esb/photo"));
    }

    private InboundCleaner cleaner(Map<String, String> extra) {
        Map<String, String> m = new HashMap<>(extra);
        VoiceProperties props = ListingInboundLocatorTest.props(m);
        ListingInboundLocator locator = new ListingInboundLocator(
                k -> k == InboundKind.MEET ? meet : tmp.resolve("esb/photo"), props, clock);
        return new InboundCleaner(locator, props, clock);
    }

    private InboundCleaner cleaner() {
        return cleaner(Map.of());
    }

    private Path put(String rel, Duration age) throws IOException {
        Path p = meet.resolve(rel);
        Files.createDirectories(p.getParent());
        Files.write(p, new byte[]{1, 2, 3});
        Files.setLastModifiedTime(p, FileTime.from(clock.instant().minus(age)));
        return p;
    }

    private static InboundKey key(String docId) {
        return new InboundKey(InboundKind.MEET, docId, docId + ".m4a", "m4a", "TARE-" + docId);
    }

    @Test
    @DisplayName("끝난 건 — 그 DOC_ID 의 파일을 모두(다른 날짜 폴더 사본 · 같은 폴더의 확장자만 다른 것) 지운다 · 다른 건은 그대로")
    void doneDeletesEveryNamedFile() throws IOException {
        Path today = put("20261129/DOC1.wav", Duration.ofHours(1));
        Path older = put("20261128/DOC1.wav", Duration.ofDays(1));
        Path twin = put("20261129/doc1.mp3", Duration.ofHours(1));
        Path other = put("20261129/DOC2.wav", Duration.ofHours(1));

        InboundCleaner.Report r = cleaner().cleanUp(InboundKind.MEET, List.of(key("DOC1")));

        assertThat(today).doesNotExist();
        assertThat(older).doesNotExist();
        assertThat(twin).doesNotExist();
        assertThat(other).as("끝나지 않은 건 · 대상 밖 파일은 남긴다").exists();
        assertThat(r.deleted()).isEqualTo(3);
        assertThat(r.deleteFailed()).isZero();
        assertThat(r.summary()).startsWith("끝난 건 파일 3개 지움").doesNotContain("DOC1");
    }

    @Test
    @DisplayName("delete-after=NEVER — 끝난 건도 오래된 파일도 지우지 않는다(시험 · 실데이터)")
    void neverDeletesNothing() throws IOException {
        Path done = put("20261129/DOC1.wav", Duration.ofHours(1));
        Path old = put("20261101/OLD.wav", Duration.ofDays(28));

        InboundCleaner.Report r = cleaner(Map.of("voice.inbound.delete-after", "NEVER"))
                .cleanUp(InboundKind.MEET, List.of(key("DOC1")));

        assertThat(done).exists();
        assertThat(old).exists();
        assertThat(r.note()).contains("delete-after=NEVER");
        assertThat(r.deleted() + r.purged()).isZero();
    }

    @Test
    @DisplayName("보관 기간 청소 — 루트는 수정 시각으로 · 날짜 폴더는 폴더 날짜와 수정 시각이 둘 다 지나야 · 빈 지난 날짜 폴더는 지운다")
    void retentionNeedsBothDirDateAndMtime() throws IOException {
        Path rootOld = put("OLD.wav", Duration.ofDays(10));
        Path rootNew = put("NEW.wav", Duration.ofDays(2));
        Path rootTmp = put("half.wav.tmp", Duration.ofDays(9));
        Path oldDirOld = put("20261115/A.wav", Duration.ofDays(14));
        Path oldDirNew = put("20261116/B.wav", Duration.ofHours(5));
        Path newDirOldMtime = put("20261128/C.wav", Duration.ofDays(400));
        Path notDate = put("keep/D.wav", Duration.ofDays(30));
        Path withSub = put("20261110/sub/E.wav", Duration.ofDays(20));

        InboundCleaner.Report r = cleaner().cleanUp(InboundKind.MEET, List.of());

        assertThat(rootOld).doesNotExist();
        assertThat(rootTmp).as("쓰다 만 임시 이름도 기간이 지나면 치운다").doesNotExist();
        assertThat(rootNew).exists();
        assertThat(oldDirOld).doesNotExist();
        assertThat(oldDirOld.getParent()).as("비게 된 지난 날짜 폴더").doesNotExist();
        assertThat(oldDirNew).as("폴더는 지났어도 막 넣은 파일(수정 시각)은 남긴다").exists();
        assertThat(oldDirNew.getParent()).exists();
        assertThat(newDirOldMtime).as("수정 시각이 원본대로여도 최근 날짜 폴더면 남긴다(Q-a)").exists();
        assertThat(notDate).as("날짜 이름이 아닌 하위 폴더는 건드리지 않는다").exists();
        assertThat(withSub).as("날짜 폴더의 하위 폴더 안은 보지 않는다").exists();
        assertThat(withSub.getParent().getParent()).as("하위 폴더가 있으면 날짜 폴더를 지우지 않는다").exists();
        assertThat(r.purged()).isEqualTo(3);
        assertThat(r.purgedDirs()).isEqualTo(1);
    }

    @Test
    @DisplayName("retention-days=0 이면 청소하지 않는다 — 끝난 건만 지운다")
    void retentionOff() throws IOException {
        Path old = put("OLD.wav", Duration.ofDays(100));
        Path done = put("DOC1.wav", Duration.ofDays(100));

        InboundCleaner.Report r = cleaner(Map.of("voice.inbound.retention-days", "0"))
                .cleanUp(InboundKind.MEET, List.of(key("DOC1")));

        assertThat(old).exists();
        assertThat(done).doesNotExist();
        assertThat(r.purged()).isZero();
    }

    @Test
    @DisplayName("폴더를 못 읽으면 경고만 — 예외 없이 사유를 남긴다(다음 배치가 다시 한다)")
    void unreadableFolderWarnsOnly() throws IOException {
        Files.delete(meet);

        InboundCleaner c = cleaner();
        assertThatCode(() -> c.cleanUp(InboundKind.MEET, List.of(key("DOC1")))).doesNotThrowAnyException();
        InboundCleaner.Report r = c.cleanUp(InboundKind.MEET, List.of(key("DOC1")));

        assertThat(r.note()).contains("끝난 건을 지우지 못함").contains("보관 기간 청소 못 함");
        assertThat(r.deleted()).isZero();
        assertThat(r.summary()).as("청소하지 못했는데 '청소 0개' 로 적지 않는다").doesNotContain("보관 기간 청소 0개");
    }

    @Test
    @DisplayName("날짜 폴더 이름 — YYYYMMDD 만 날짜로 본다")
    void dateDirNames() {
        assertThat(InboundCleaner.dateOf("20261129")).isNotNull();
        assertThat(InboundCleaner.dateOf("20261332")).isNull();
        assertThat(InboundCleaner.dateOf("2026-11-29")).isNull();
        assertThat(InboundCleaner.dateOf("keep")).isNull();
    }
}
