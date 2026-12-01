package egovframework.unstructured.collector.image.source;

import egovframework.unstructured.collector.common.config.BoramiTableNames;
import egovframework.unstructured.collector.common.config.SourceTestFilter;
import egovframework.unstructured.collector.common.config.VoiceProperties;
import egovframework.unstructured.collector.common.model.BatchWindow;
import egovframework.unstructured.collector.image.batch.ImageTrace;
import egovframework.unstructured.collector.image.config.ImageProperties;
import egovframework.unstructured.collector.image.model.ImageTarget;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 사진 대상 조회 = ref/1201_수집쿼리.sql 이미지(날짜 1일) — 최신 1장은 생성·수정 일시 순 · 그 사진이 창 안에서 생성·수정된 수용자만 ·
 * 공통파일 DEL_YN='N'. 실제 SQL 을 H2 의 PostgreSQL(개발계) · Oracle(운영) 모드에서 돌린다.
 */
class ImageSourceQuery1201Test {

    /** 오늘 03:30 일배치 — 창 = 전날 00:00 ~ 오늘 00:00(1201 의 TRUNC(SYSDATE) - 1 ~ TRUNC(SYSDATE)). */
    private static final LocalDateTime TODAY = LocalDateTime.of(2026, 12, 2, 0, 0);
    private static final BatchWindow DAILY = BatchWindow.daily(TODAY.plusHours(3).plusMinutes(30));

    private JdbcTemplate jdbc;
    private final BoramiTableNames tables = mock(BoramiTableNames.class);

    /** 공통파일 '삭제 안 됨' 값(VOICE_FLAG_NOT_DELETED 기본 N) — 조회가 이 값으로 DEL_YN 을 본다. */
    static VoiceProperties voiceProps() {
        VoiceProperties v = mock(VoiceProperties.class, RETURNS_DEEP_STUBS);
        when(v.source().flag().notDeleted()).thenReturn("N");
        return v;
    }

    private void db(String mode) {
        jdbc = new JdbcTemplate(new DriverManagerDataSource(
                "jdbc:h2:mem:img1201" + mode + ";MODE=" + mode + ";DB_CLOSE_DELAY=-1", "sa", ""));
        tearDown();
        jdbc.execute("CREATE TABLE TB_IRIM_BSIF_DS (CORR_NO VARCHAR(18) NOT NULL, IMAGE_SN SMALLINT NOT NULL, IMAGE_SE_CD VARCHAR(1),"
                + " IMAGE_CMMN_FILE_ID VARCHAR(20), CRT_DT TIMESTAMP, MDFCN_DT TIMESTAMP, PRIMARY KEY (CORR_NO, IMAGE_SN))");
        jdbc.execute("CREATE TABLE TB_IRIM_PRBS_BS (CORR_NO VARCHAR(18) NOT NULL PRIMARY KEY, ACMD_STTUS_CD VARCHAR(1))");
        jdbc.execute("CREATE TABLE TB_SMSM_CMFI_BS (CMMN_FILE_ID VARCHAR(20) NOT NULL PRIMARY KEY, DOC_ID VARCHAR(40), DEL_YN VARCHAR(1))");
        when(tables.irimBsifDs()).thenReturn("TB_IRIM_BSIF_DS");
        when(tables.irimPrbsBs()).thenReturn("TB_IRIM_PRBS_BS");
        when(tables.smsmCmfiBs()).thenReturn("TB_SMSM_CMFI_BS");
    }

    @AfterEach
    void tearDown() {
        if (jdbc != null) {
            jdbc.execute("DROP TABLE IF EXISTS TB_IRIM_BSIF_DS");
            jdbc.execute("DROP TABLE IF EXISTS TB_IRIM_PRBS_BS");
            jdbc.execute("DROP TABLE IF EXISTS TB_SMSM_CMFI_BS");
        }
    }

    private ImageSourceService service() {
        ImageProperties props = new ImageProperties("1", "", 4, 2000, List.of("Y", "I", "C"), false, null, "IMAGE_COLLECT",
                ImageProperties.Decrypt.SKIP);
        return new ImageSourceService(jdbc, tables, voiceProps(), props, mock(ImageTrace.class), SourceTestFilter.none());
    }

    /** 사진 한 장(수용 중) — 공통파일 DEL_YN 은 delYn(null 이면 공통파일 행이 없다). */
    private void photo(String corr, int sn, LocalDateTime crt, LocalDateTime mdfcn, String delYn) {
        String fid = corr + "-" + sn;
        jdbc.update("INSERT INTO TB_IRIM_BSIF_DS VALUES (?, ?, '1', ?, ?, ?)", corr, sn, fid, ts(crt), ts(mdfcn));
        if (delYn != null) {
            jdbc.update("INSERT INTO TB_SMSM_CMFI_BS VALUES (?, ?, ?)", fid, "DOC-" + fid, delYn);
        }
        if (jdbc.queryForObject("SELECT COUNT(*) FROM TB_IRIM_PRBS_BS WHERE CORR_NO = ?", Integer.class, corr) == 0) {
            jdbc.update("INSERT INTO TB_IRIM_PRBS_BS VALUES (?, 'Y')", corr);
        }
    }

    private static Timestamp ts(LocalDateTime t) {
        return t == null ? null : Timestamp.valueOf(t);
    }

    /** 청크 2명씩 끝까지 — 창이 있어도 키셋 커서가 이어지는지 같이 본다. */
    private List<String> read(BatchWindow window) {
        ImageSourceService.Cursor c = service().open(new ImageSourceService.Selection(null, null, null, window), 2);
        List<String> out = new ArrayList<>();
        for (int guard = 0; guard < 50; guard++) {
            List<ImageTarget> rows = c.next();
            if (rows.isEmpty()) {
                return out;
            }
            rows.forEach(t -> out.add(t.corrNo() + "#" + t.imageSn()));
        }
        throw new AssertionError("0건이 오지 않는다");
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"PostgreSQL", "Oracle"})
    @DisplayName("일배치 창 — 최신 사진이 어제 생성되거나 수정된 수용자만 · 그 전이거나 오늘이면 뺀다 · 창 없으면 전원")
    void dailyWindow(String mode) {
        db(mode);
        LocalDateTime yesterday = TODAY.minusDays(1);
        photo("A", 1, yesterday.plusHours(9), null, "N");                    // 어제 생성 → 대상
        photo("B", 1, TODAY.minusDays(30), yesterday.plusHours(15), "N");   // 옛 사진을 어제 수정 → 대상
        photo("C", 1, TODAY.minusDays(30), TODAY.minusDays(2), "N");        // 그저께 수정 → 뺌
        photo("D", 1, TODAY.plusHours(1), null, "N");                       // 오늘 생성 → 내일 배치 몫
        photo("E", 1, yesterday, null, "N");                                // 창 시작 시각(포함)
        photo("F", 1, TODAY, null, "N");                                    // 창 끝 시각(미포함)

        assertThat(DAILY.from()).isEqualTo(yesterday);
        assertThat(DAILY.to()).isEqualTo(TODAY);
        assertThat(read(DAILY)).containsExactly("A#1", "B#1", "E#1");
        assertThat(read(null)).as("창 없음(수동 실행 · 시험) = 전원").containsExactly("A#1", "B#1", "C#1", "D#1", "E#1", "F#1");
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"PostgreSQL", "Oracle"})
    @DisplayName("최신 1장 = 생성·수정 일시가 가장 늦은 사진 — 순번이 커도 더 오래된 사진은 아니다 · 일시가 같으면 순번 큰 것")
    void latestByDate(String mode) {
        db(mode);
        LocalDateTime yesterday = TODAY.minusDays(1);
        photo("G", 1, TODAY.minusDays(60), yesterday.plusHours(10), "N");   // 순번 1 을 어제 고쳤다
        photo("G", 2, TODAY.minusDays(30), null, "N");                      // 순번 2 는 한 달 전 사진 → 최신은 순번 1
        photo("H", 1, yesterday.plusHours(8), null, "N");
        photo("H", 2, yesterday.plusHours(8), null, "N");                   // 일시가 같다 → 순번 큰 2
        photo("I", 1, yesterday.plusHours(8), null, "N");
        photo("I", 2, TODAY.plusHours(1), null, "N");                       // 오늘 새 사진이 최신 → 어제 창에서는 빠진다

        assertThat(read(DAILY)).containsExactly("G#1", "H#2");
        assertThat(read(null)).containsExactly("G#1", "H#2", "I#2");
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"PostgreSQL", "Oracle"})
    @DisplayName("공통파일이 지워졌거나(DEL_YN='Y') 없으면 뺀다 — 옛 사진으로 넘어가지 않는다(1201 의 JOIN · DEL_YN='N')")
    void commonFileMustBeLive(String mode) {
        db(mode);
        LocalDateTime yesterday = TODAY.minusDays(1);
        photo("J", 1, yesterday.plusHours(1), null, "N");     // 살아 있음 → 대상
        photo("K", 1, yesterday.minusDays(5), null, "N");     // 옛 사진은 살아 있지만
        photo("K", 2, yesterday.plusHours(2), null, "Y");     // 최신 사진의 공통파일이 지워짐 → K 는 빠진다
        photo("L", 1, yesterday.plusHours(3), null, null);    // 공통파일 행 없음 → 뺀다

        assertThat(read(DAILY)).containsExactly("J#1");
        assertThat(read(null)).as("창 없이도 같은 규칙").containsExactly("J#1");
    }
}
