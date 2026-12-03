package egovframework.unstructured.collector.common.inbound;

import egovframework.unstructured.collector.common.config.VoiceProperties.InboundNaming;
import egovframework.unstructured.collector.common.model.VoiceKind;
import egovframework.unstructured.collector.common.model.VoiceTarget;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** SAVE_NAME 규칙 — ref/1203_수집쿼리_전달용.sql 의 SAVE_FILE_NM 과 같은 이름으로 찾는다. */
class InboundKeySaveNameTest {

    private static final Instant T = Instant.parse("2026-12-02T09:00:00Z");

    private static VoiceTarget meet(String corrNo, String tareFileNo, String cmmnFileId) {
        return new VoiceTarget(VoiceKind.MEET, corrNo, tareFileNo, "DOC-" + tareFileNo, null, true, null,
                "/rec", "rec_001.wav", null, LocalDateTime.of(2026, 12, 1, 10, 0), "orig.M4A", cmmnFileId);
    }

    private static InboundIndex index(String... names) {
        Path root = Path.of("rcv");
        List<InboundIndex.Entry> files = java.util.Arrays.stream(names)
                .map(n -> new InboundIndex.Entry(root.resolve(n), 10, T)).toList();
        return new InboundIndex(InboundKind.MEET, root, List.of(root), files, List.of(), false, T);
    }

    @Test
    @DisplayName("이름 = {앞머리}_{교정번호}_{녹취키 · 순번}_{공통파일 ID} — 쿼리와 같은 식")
    void stemMatchesQueryFormula() {
        assertThat(InboundKey.meet(meet("2026001", "T-77", "F0001")).saveStem()).isEqualTo("MEET_2026001_20261201_T-77_F0001");
        assertThat(InboundKey.photo("D9", "a.JPG", "2026001", "20261130", 3, "F0009").saveStem()).isEqualTo("PHOTO_2026001_20261130_3_F0009");
        assertThat(InboundKey.photo("D9", "a.JPG", "2026001", "20261130", 3, "F0009").bizKey()).isEqualTo("2026001#3");
    }

    @Test
    @DisplayName("영문 · 숫자 · '-' 밖의 문자는 '-' 로 — 경로 문자 · 구분자('_') · 공백이 이름을 깨지 않는다")
    void unsafeCharactersBecomeDash() {
        assertThat(InboundKey.saveStem("MEET", " 20/26 ", "a_b", "x:y.z")).isEqualTo("MEET_20-26_a-b_x-y-z");
    }

    @Test
    @DisplayName("값이 하나라도 비면 이름을 만들지 않는다 — 찾을 수 없는 건(기다리지 않고 사유를 남긴다)")
    void blankPartMeansUnsearchable() {
        InboundKey noFileId = InboundKey.meet(meet("2026001", "T-77", null));
        assertThat(noFileId.saveStem()).isNull();
        assertThat(noFileId.searchable(InboundNaming.SAVE_NAME)).isFalse();
        assertThat(noFileId.searchable(InboundNaming.DOC_ID)).as("DOC_ID 규칙은 그대로").isTrue();
        assertThat(InboundKey.photo("D", "a.jpg", "k").searchable(InboundNaming.SAVE_NAME)).isFalse();
    }

    @Test
    @DisplayName("찾는 이름은 stem(소문자) · 사유 문구는 {이름}.* · 시뮬레이터가 넣는 이름은 {이름}.{확장자}")
    void lookupLabelAndPlacedName() {
        InboundKey k = InboundKey.meet(meet("2026001", "T-77", "F0001"));
        assertThat(k.lookupName(InboundNaming.SAVE_NAME)).isEqualTo("meet_2026001_20261201_t-77_f0001");
        assertThat(k.expectedLabel(InboundNaming.SAVE_NAME)).isEqualTo("MEET_2026001_20261201_T-77_F0001.*");
        assertThat(k.placedName(InboundNaming.SAVE_NAME, "wav")).isEqualTo("MEET_2026001_20261201_T-77_F0001.m4a");
        assertThat(k.lookupName(InboundNaming.DOC_ID)).isEqualTo("doc-t-77");
    }

    @Test
    @DisplayName("생성일 = CRT_DT 의 YYYYMMDD · 없으면 00000000(1203 수집쿼리 NVL 과 같다)")
    void photoRegYmd() {
        assertThat(InboundKey.regYmd(java.sql.Timestamp.valueOf("2026-11-30 23:59:59"))).isEqualTo("20261130");
        assertThat(InboundKey.regYmd((LocalDateTime) null)).isEqualTo("00000000");
        assertThat(InboundKey.photo("D9", "a.jpg", "2026001", InboundKey.regYmd((LocalDateTime) null), 3, "F0009").saveStem())
                .isEqualTo("PHOTO_2026001_00000000_3_F0009");
    }

    @Test
    @DisplayName("접견 생성일이 비면 00000000 · 1202 이름(날짜 없음)은 걸리지 않는다")
    void meetCrtYmd() {
        VoiceTarget noDate = new VoiceTarget(VoiceKind.MEET, "2026001", "T-77", "DOC-T-77", null, true, null,
                "/rec", "rec_001.wav", null, null, "orig.M4A", "F0001");
        assertThat(InboundKey.meet(noDate).saveStem()).isEqualTo("MEET_2026001_00000000_T-77_F0001");
        assertThat(index("MEET_2026001_T-77_F0001.m4a").find(InboundKey.meet(meet("2026001", "T-77", "F0001")),
                InboundNaming.SAVE_NAME).status()).isEqualTo(InboundIndex.Status.MISSING);
    }

    @Test
    @DisplayName("SAVE_NAME 으로 찾는다 — DOC_ID 이름 파일 · 사진 이름 파일은 걸리지 않는다 · 대소문자 무시")
    void findsBySaveName() {
        InboundIndex idx = index("meet_2026001_20261201_T-77_F0001.m4a", "DOC-T-77.m4a", "PHOTO_2026001_3_F0009.jpg");
        InboundKey k = InboundKey.meet(meet("2026001", "T-77", "F0001"));

        InboundIndex.Lookup hit = idx.find(k, InboundNaming.SAVE_NAME);
        assertThat(hit.status()).isEqualTo(InboundIndex.Status.FOUND);
        assertThat(hit.chosen().name()).isEqualTo("meet_2026001_20261201_T-77_F0001.m4a");
        assertThat(idx.extrasAgainst(List.of(k), InboundNaming.SAVE_NAME)).as("DOC_ID 이름 · 사진 파일은 대상 밖").isEqualTo(2);

        assertThat(idx.find(InboundKey.meet(meet("2026001", "T-78", "F0001")), InboundNaming.SAVE_NAME).status())
                .as("녹취키가 다르면 다른 건").isEqualTo(InboundIndex.Status.MISSING);
    }

    @Test
    @DisplayName("같은 DOC_ID 를 두 건이 써도 이름이 갈린다 — DOC_ID 규칙에서는 모호하던 경우")
    void sharedDocIdNoLongerCollides() {
        InboundKey a = InboundKey.photo("DOCP", "a.jpg", "C1", "20261130", 1, "F1");
        InboundKey b = InboundKey.photo("DOCP", "b.jpg", "C2", "20261130", 1, "F2");
        InboundIndex idx = index("PHOTO_C1_20261130_1_F1.jpg", "PHOTO_C2_20261130_1_F2.jpg");

        assertThat(idx.find(a, InboundNaming.SAVE_NAME).chosen().name()).isEqualTo("PHOTO_C1_20261130_1_F1.jpg");
        assertThat(idx.find(b, InboundNaming.SAVE_NAME).chosen().name()).isEqualTo("PHOTO_C2_20261130_1_F2.jpg");
    }

    @Test
    @DisplayName("같은 폴더에 확장자만 다른 같은 이름 둘이면 모호 — DOC_ID 규칙과 같은 판단")
    void sameStemTwiceIsAmbiguous() {
        InboundIndex idx = index("MEET_2026001_20261201_T-77_F0001.m4a", "MEET_2026001_20261201_T-77_F0001.wav");
        assertThat(idx.find(InboundKey.meet(meet("2026001", "T-77", "F0001")), InboundNaming.SAVE_NAME).status())
                .isEqualTo(InboundIndex.Status.AMBIGUOUS);
    }

    @Test
    @DisplayName("SYNCED + SAVE_NAME 은 기동할 수 있다(MANIFEST 만 막는다)")
    void configAllowsSaveName() {
        InboundConfig.check(egovframework.unstructured.collector.common.config.VoiceProperties.AcquireMode.SYNCED,
                egovframework.unstructured.collector.common.config.VoiceProperties.XvarmJoin.NONE, InboundNaming.SAVE_NAME);
    }
}
