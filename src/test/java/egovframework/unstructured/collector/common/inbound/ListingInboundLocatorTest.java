package egovframework.unstructured.collector.common.inbound;

import egovframework.unstructured.collector.common.config.VoiceProperties;
import egovframework.unstructured.collector.common.config.VoiceProperties.InboundNaming;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 동기화 폴더 읽기(2-1) — 계획서 3.3 단위 체크: 루트 · 날짜 폴더 · 대소문자 · 임시 이름 제외 · 같은 stem 둘 = 모호 ·
 * 폴더 없음은 빈 폴더와 구분해 오류 · {@code Files.exists} 를 쓰지 않음.
 */
class ListingInboundLocatorTest {

    @TempDir
    Path tmp;

    /** 오늘 = 2026-11-29(KST) 03:30 — 일배치 시각. */
    private final FakeTime clock = new FakeTime(LocalDateTime.of(2026, 11, 29, 3, 30));

    static VoiceProperties props(Map<String, String> overrides) {
        return new Binder(new MapConfigurationPropertySource(overrides)).bindOrCreate("voice", VoiceProperties.class);
    }

    private ListingInboundLocator locator(Map<String, String> overrides) {
        Path meet = tmp.resolve("meet");
        Path photo = tmp.resolve("photo");
        return new ListingInboundLocator(k -> k == InboundKind.MEET ? meet : photo, props(overrides), clock);
    }

    private Path put(String rel, String body) throws IOException {
        Path p = tmp.resolve(rel);
        Files.createDirectories(p.getParent());
        Files.writeString(p, body, StandardCharsets.UTF_8);
        return p;
    }

    private static InboundKey key(String docId) {
        return new InboundKey(InboundKind.MEET, docId, docId + ".wav", "wav", "K-" + docId);
    }

    @Test
    @DisplayName("루트와 최근 3일 날짜 폴더(오늘 · 어제 · 그제)를 읽는다 — 그보다 오래된 날짜 폴더 · 날짜가 아닌 폴더는 읽지 않는다")
    void readsRootAndRecentDateDirs() throws IOException {
        put("meet/DOC1.wav", "a");
        put("meet/20261129/DOC2.wav", "b");
        put("meet/20261127/DOC3.wav", "c");
        put("meet/20261126/DOC4.wav", "d");
        put("meet/other/DOC5.wav", "e");

        InboundIndex idx = locator(Map.of()).snapshot(InboundKind.MEET);

        assertThat(idx.find(key("DOC1"), InboundNaming.DOC_ID).status()).isEqualTo(InboundIndex.Status.FOUND);
        assertThat(idx.find(key("DOC2"), InboundNaming.DOC_ID).status()).isEqualTo(InboundIndex.Status.FOUND);
        assertThat(idx.find(key("DOC3"), InboundNaming.DOC_ID).status()).isEqualTo(InboundIndex.Status.FOUND);
        assertThat(idx.find(key("DOC4"), InboundNaming.DOC_ID).status()).as("4일 전 폴더").isEqualTo(InboundIndex.Status.MISSING);
        assertThat(idx.find(key("DOC5"), InboundNaming.DOC_ID).status()).as("날짜가 아닌 폴더").isEqualTo(InboundIndex.Status.MISSING);
        assertThat(idx.total()).isEqualTo(3);
        assertThat(idx.dirs()).extracting(p -> p.getFileName().toString()).containsExactlyInAnyOrder("meet", "20261129", "20261127");
    }

    @Test
    @DisplayName("날짜 폴더를 안 쓰는 설정이면 루트만 본다")
    void rootOnlyWithoutDateSubdir() throws IOException {
        put("meet/DOC1.wav", "a");
        put("meet/20261129/DOC2.wav", "b");

        InboundIndex idx = locator(Map.of("voice.inbound.date-subdir", "false")).snapshot(InboundKind.MEET);

        assertThat(idx.find(key("DOC1"), InboundNaming.DOC_ID).status()).isEqualTo(InboundIndex.Status.FOUND);
        assertThat(idx.find(key("DOC2"), InboundNaming.DOC_ID).status()).isEqualTo(InboundIndex.Status.MISSING);
    }

    @Test
    @DisplayName("DOC_ID 로 찾을 때 대소문자를 가리지 않고, 확장자가 공통파일과 달라도 찾는다(형식은 매직 넘버로 본다)")
    void caseInsensitiveStemAnyExtension() throws IOException {
        put("meet/20261128/doc1.WAV", "a");

        InboundIndex.Lookup l = locator(Map.of()).snapshot(InboundKind.MEET)
                .find(new InboundKey(InboundKind.MEET, "DOC1", "x.mp3", "mp3", "K"), InboundNaming.DOC_ID);

        assertThat(l.status()).isEqualTo(InboundIndex.Status.FOUND);
        assertThat(l.chosen().ext()).isEqualTo("wav");
    }

    @Test
    @DisplayName("쓰는 중 · 숨김 이름(*.tmp · *.part · .*)은 대조에서 빼고 따로 둔다(보관 기간 청소만 본다)")
    void ignoresTemporaryNames() throws IOException {
        put("meet/20261129/DOC1.tmp", "a");
        put("meet/20261129/DOC2.part", "b");
        put("meet/.DOC3.wav", "c");

        InboundIndex idx = locator(Map.of()).snapshot(InboundKind.MEET);

        assertThat(idx.find(key("DOC1"), InboundNaming.DOC_ID).status()).isEqualTo(InboundIndex.Status.MISSING);
        assertThat(idx.find(key("DOC2"), InboundNaming.DOC_ID).status()).isEqualTo(InboundIndex.Status.MISSING);
        assertThat(idx.total()).isZero();
        assertThat(idx.ignored()).hasSize(3);
    }

    @Test
    @DisplayName("같은 폴더에 같은 stem 이 둘이면 모호 — 날짜 폴더가 다르면 늦게 쓴 것을 고르고 나머지는 사본")
    void ambiguousOnlyWithinOneFolder() throws IOException {
        put("meet/20261129/DOC1.wav", "a");
        put("meet/20261129/DOC1.mp3", "b");
        Path older = put("meet/20261128/DOC2.wav", "old");
        Path newer = put("meet/20261129/DOC2.wav", "new");
        Files.setLastModifiedTime(older, FileTime.from(clock.instant().minusSeconds(86_400)));
        Files.setLastModifiedTime(newer, FileTime.from(clock.instant().minusSeconds(600)));

        InboundIndex idx = locator(Map.of()).snapshot(InboundKind.MEET);

        InboundIndex.Lookup a = idx.find(key("DOC1"), InboundNaming.DOC_ID);
        assertThat(a.status()).isEqualTo(InboundIndex.Status.AMBIGUOUS);
        assertThat(a.conflicts()).extracting(InboundIndex.Entry::name).containsExactlyInAnyOrder("DOC1.wav", "DOC1.mp3");
        InboundIndex.Lookup b = idx.find(key("DOC2"), InboundNaming.DOC_ID);
        assertThat(b.status()).isEqualTo(InboundIndex.Status.FOUND);
        assertThat(b.chosen().path()).isEqualTo(newer);
        assertThat(b.copies()).extracting(InboundIndex.Entry::path).containsExactly(older);
        assertThat(b.all()).hasSize(2);
    }

    @Test
    @DisplayName("폴더가 없으면 오류(마운트 끊김 · 기다리지 않는다) — 빈 폴더는 오류가 아니라 0개")
    void missingFolderIsNotEmptyFolder() throws IOException {
        assertThatThrownBy(() -> locator(Map.of()).snapshot(InboundKind.MEET))
                .isInstanceOf(InboundUnreadableException.class)
                .hasMessageContaining("동기화 폴더를 읽을 수 없다").hasMessageContaining("폴더가 없다");

        Files.createDirectories(tmp.resolve("meet"));
        assertThat(locator(Map.of()).snapshot(InboundKind.MEET).total()).isZero();
    }

    @Test
    @DisplayName("끝 표식 — 오늘(KST) 쓴 것만 '끝'으로 본다 · 어제 것은 무시 · 표식은 대조 대상이 아니다")
    void doneMarkerOnlyWhenWrittenToday() throws IOException {
        Path marker = put("meet/_DONE", "");
        Map<String, String> o = Map.of("voice.inbound.reconcile.done-marker", "_DONE");

        Files.setLastModifiedTime(marker, FileTime.from(clock.instant().minusSeconds(2 * 3600)));   // 오늘 01:30
        InboundIndex today = locator(o).snapshot(InboundKind.MEET);
        assertThat(today.doneMarker()).isTrue();
        assertThat(today.total()).isZero();
        assertThat(today.find(key("_DONE"), InboundNaming.DOC_ID).status()).isEqualTo(InboundIndex.Status.MISSING);

        Files.setLastModifiedTime(marker, FileTime.from(clock.instant().minusSeconds(5 * 3600)));   // 어제 22:30
        assertThat(locator(o).snapshot(InboundKind.MEET).doneMarker()).isFalse();
        assertThat(locator(Map.of()).snapshot(InboundKind.MEET).doneMarker()).as("표식 이름을 안 주면 보지 않는다").isFalse();
    }

    @Test
    @DisplayName("ORIGINAL 규칙 — 원본 파일명 그대로(대소문자 무시)")
    void originalNaming() throws IOException {
        put("photo/20261128/IMG_0001.JPG", "a");
        Map<String, String> o = new HashMap<>();
        o.put("voice.inbound.naming", "ORIGINAL");

        InboundIndex idx = locator(o).snapshot(InboundKind.PHOTO);

        assertThat(idx.find(InboundKey.photo("D1", "img_0001.jpg", "C#1"), InboundNaming.ORIGINAL).status())
                .isEqualTo(InboundIndex.Status.FOUND);
        assertThat(idx.find(InboundKey.photo("IMG_0001", "other.jpg", "C#2"), InboundNaming.ORIGINAL).status())
                .as("ORIGINAL 에서는 DOC_ID 로 찾지 않는다").isEqualTo(InboundIndex.Status.MISSING);
    }

    @Test
    @DisplayName("기대 목록 어느 건에도 걸리지 않은 파일 수(대상 밖)를 센다")
    void countsExtras() throws IOException {
        put("meet/20261129/DOC1.wav", "a");
        put("meet/20261129/OTHER1.wav", "b");
        put("meet/20261129/OTHER2.wav", "c");

        InboundIndex idx = locator(Map.of()).snapshot(InboundKind.MEET);

        assertThat(idx.extrasAgainst(java.util.List.of(key("DOC1"), key("DOC9")), InboundNaming.DOC_ID)).isEqualTo(2);
    }

    /** 수신 폴더 tmp/meet · 정리 폴더 tmp/sorted-meet. */
    private ListingInboundLocator sortingLocator(Map<String, String> overrides) {
        return new ListingInboundLocator(k -> tmp.resolve("meet"), k -> tmp.resolve("sorted-meet"), props(overrides), clock);
    }

    @Test
    @DisplayName("정리 폴더도 읽는다 — 루트 + 청소 전 날짜 폴더(보관 7일 + 오늘 = 11-22 까지) · 정리 폴더의 끝 표식은 보지 않는다")
    void readsSortedFolder() throws IOException {
        Files.createDirectories(tmp.resolve("meet"));
        put("sorted-meet/20261129/DOC1.wav", "a");
        put("sorted-meet/DOC2.wav", "b");
        put("sorted-meet/20261122/DOC3.wav", "c");
        put("sorted-meet/20261121/DOC4.wav", "d");
        put("sorted-meet/_DONE", "");

        InboundIndex idx = sortingLocator(Map.of("voice.inbound.reconcile.done-marker", "_DONE",
                "voice.inbound.retention-days", "7")).snapshot(InboundKind.MEET);   // 보관 7일 기준 날짜(기본은 60)

        for (String d : new String[]{"DOC1", "DOC2", "DOC3"}) {
            InboundIndex.Lookup l = idx.find(key(d), InboundNaming.DOC_ID);
            assertThat(l.status()).as(d).isEqualTo(InboundIndex.Status.FOUND);
            assertThat(l.chosen().sorted()).as(d).isTrue();
        }
        assertThat(idx.find(key("DOC4"), InboundNaming.DOC_ID).status()).as("청소 대상 날짜 폴더").isEqualTo(InboundIndex.Status.MISSING);
        assertThat(idx.doneMarker()).isFalse();
        assertThat(idx.inboundTotal()).isZero();
        assertThat(idx.total()).isEqualTo(3);
    }

    @Test
    @DisplayName("같은 이름이 수신 · 정리 폴더에 다 있으면 수신 폴더(새로 온 것)를 고른다 — 폴더가 달라 모호가 아니다")
    void inboundWinsOverSorted() throws IOException {
        Path rcv = put("meet/20261128/DOC1.wav", "new");
        Path sorted = put("sorted-meet/20261129/DOC1.mp3", "old");
        Files.setLastModifiedTime(rcv, FileTime.from(clock.instant().minusSeconds(86_400)));
        Files.setLastModifiedTime(sorted, FileTime.from(clock.instant().minusSeconds(60)));

        InboundIndex.Lookup l = sortingLocator(Map.of()).snapshot(InboundKind.MEET).find(key("DOC1"), InboundNaming.DOC_ID);

        assertThat(l.status()).isEqualTo(InboundIndex.Status.FOUND);
        assertThat(l.chosen().path()).as("수정 시각이 더 이르더라도").isEqualTo(rcv);
        assertThat(l.copies()).extracting(InboundIndex.Entry::path).containsExactly(sorted);
    }

    @Test
    @DisplayName("대상 밖 · 빈 폴더 판정은 수신 폴더만 센다 — 정리 폴더의 남은 파일(재처리 몫)은 대상 밖이 아니다")
    void extrasCountInboundOnly() throws IOException {
        put("meet/20261129/DOC1.wav", "a");
        put("meet/20261129/OTHER1.wav", "b");
        put("sorted-meet/20261129/OTHER2.wav", "c");

        InboundIndex idx = sortingLocator(Map.of()).snapshot(InboundKind.MEET);

        assertThat(idx.extrasAgainst(java.util.List.of(key("DOC1")), InboundNaming.DOC_ID)).isEqualTo(1);
        assertThat(idx.inboundTotal()).isEqualTo(2);
        assertThat(idx.total()).isEqualTo(3);
    }

    @Test
    @DisplayName("정리 폴더가 없어도 된다(아직 옮긴 적 없음) · 정리 폴더가 수신 폴더와 같으면 무시한다(두 번 읽지 않음)")
    void missingOrSameSortedFolder() throws IOException {
        put("meet/DOC1.wav", "a");

        assertThat(sortingLocator(Map.of()).snapshot(InboundKind.MEET).total()).isEqualTo(1);

        ListingInboundLocator same = new ListingInboundLocator(k -> tmp.resolve("meet"), k -> tmp.resolve("meet/."), props(Map.of()), clock);
        assertThat(same.sortedRoot(InboundKind.MEET)).isNull();
        assertThat(same.snapshot(InboundKind.MEET).total()).isEqualTo(1);
        assertThat(locator(Map.of()).sortedRoot(InboundKind.MEET)).as("3인자 생성자 = 정리 폴더 없음").isNull();
    }

    @Test
    @DisplayName("로케이터는 이름을 묻지 않는다 — Files.exists · notExists · isRegularFile · isDirectory 를 쓰지 않는다(NFS negative dentry)")
    void neverProbesNamesDirectly() throws IOException {
        String src = Files.readString(Path.of(
                "src/main/java/egovframework/unstructured/collector/common/inbound/ListingInboundLocator.java"));
        assertThat(src).doesNotContainPattern("Files\\.(exists|notExists|isRegularFile|isDirectory)\\(");
    }
}
