package egovframework.unstructured.collector.voice.source;

import egovframework.unstructured.collector.common.config.DbKindDetector;
import egovframework.unstructured.collector.common.config.BoramiTableNames;
import egovframework.unstructured.collector.common.config.MockDatasetState;
import egovframework.unstructured.collector.common.config.VoiceDirState;
import egovframework.unstructured.collector.common.config.VoiceModeState;
import egovframework.unstructured.collector.common.config.VoiceProperties;
import egovframework.unstructured.collector.common.model.VoiceKind;
import egovframework.unstructured.collector.common.util.SilentWav;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/** 시뮬레이션 데이터 — DB 메타(보라미·XVARM) + 물리 더미 음성 파일을 한 번에 만들고 지운다. */
@Log4j2
@Service
@RequiredArgsConstructor
public class SimulationDataService {

    /** 시연 기본 — 트랙별 일배치 5건(어제 하루) + 주기배치 2건(10분 창 1 · 10~20분 1) = 7건, 합계 14건. */
    public static final int DAILY_PER_KIND = 5;
    public static final int PERIODIC_PER_KIND = 2;
    /** 주기배치용 2건을 지금부터 몇 분 전에 둘지 — 트랙별. */
    private static final Map<VoiceKind, int[]> PERIODIC_OFFSET_MIN = Map.of(
            VoiceKind.MEET, new int[] {6, 18},
            VoiceKind.PHONE, new int[] {4, 16});
    /** 하루 = 86400초. 일배치용 건을 어제 00:00:00~23:59:59 에 고르게 펼 때 쓴다. */
    private static final long DAY_SECONDS = 24L * 60 * 60;
    public static final int MEET_COUNT = DAILY_PER_KIND + PERIODIC_PER_KIND;
    public static final int PHONE_COUNT = DAILY_PER_KIND + PERIODIC_PER_KIND;
    /** 대용량 시딩의 더미 파일 상한 — 넘으면 더미 파일을 쓰지 않는다(성능 테스트 상한과 같게 둔다). */
    public static final int FILE_LIMIT = 300;
    /** 성능 테스트 한 번에 만드는 최대 건수 — 운영 일일 처리 한도(300건)와 같다. */
    public static final int PERF_MAX_TOTAL = 300;
    /** 이 번호의 전화 건은 "보라미가 이미 STT 를 가지고 있는" 시나리오(계획서 Q1). */
    public static final int PHONE_WITH_SOURCE_STT = 3;
    /** 이 번호의 접견 건은 암호화되지 않은 파일 — 복호화가 통과(Noop)하는지 본다. */
    public static final int MEET_UNENCRYPTED = 2;

    private static final String USR = "simadm";
    /** 특이수용자 코드 — 001 만 마약(1) 이라 코드 필터 테스트의 기준이 된다. */
    private static final String[] SPECL_CODES = {"1", "2", "3", "0", "5"};

    private final JdbcTemplate jdbc;
    private final BoramiTableNames tables;
    private final DbKindDetector db;
    private final VoiceDirState dirs;
    private final VoiceProperties props;
    private final MockDatasetState dataset;
    private final VoiceModeState modeState;
    /** DB 구간에만 트랜잭션을 건다 — 파일 쓰기·암호화 동안 커넥션을 잡지 않게(@Transactional 은 메서드 전체를 잡는다). */
    private final PlatformTransactionManager txManager;

    /** 생성 알림 — 동기화 폴더 방식이면 보라미가 넣어 줄 파일을 흉내 낸다({@code SimInboundSync} · XVARM 제거 2-7). 시험이 직접 만들면 없다. */
    private org.springframework.context.ApplicationEventPublisher events;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setEvents(org.springframework.context.ApplicationEventPublisher events) {
        this.events = events;
    }

    // ── 조회 ──────────────────────────────────────────────────────────────

    /** 현재 상태 — DB 종류, 테이블, SIM 행 수, 더미 파일 수. 실패해도 예외 대신 사유를 싣는다. */
    public Map<String, Object> status() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("db", db.label());
        out.put("dbUrl", db.url());
        out.put("xvarmMode", tables.isXvarmMock() ? "MOCK_DEV" : "REAL");
        out.put("tables", tables.describe());
        Map<String, Object> rows = new LinkedHashMap<>();
        try {
            rows.put("inmates", count(tables.imscPtprDt(), "CORR_NO LIKE 'SIM%'"));
            rows.put("meet", count(tables.rerdTfinDs(), "TARE_FILE_NO LIKE 'SIM-MEET-%'"));
            rows.put("phone", count(tables.imphUcdrDs(), "VRFC_ESTL_ID LIKE 'SIM-PHONE-%'"));
            rows.put("cmfi", count(tables.smsmCmfiBs(), "CMMN_FILE_ID LIKE 'SIMCMFI%'"));
            rows.put("xvarm", count(tables.asysContentElement(), "ELEMENTID LIKE 'SIMDOC%'"));
        } catch (Exception e) {
            rows.put("error", rootMessage(e));
        }
        out.put("rows", rows);
        out.put("files", fileStatus());
        return out;
    }

    // ── 생성 ──────────────────────────────────────────────────────────────

    /** Clean &amp; Seed — 기존 SIM 행·더미 파일을 지운 뒤 시연 기본 10건(트랙별 일배치 3 + 주기 2)을 새로 만든다. */
    public Map<String, Object> seed() {
        return seed(DAILY_PER_KIND, DAILY_PER_KIND);
    }

    /** Clean &amp; Seed — 일배치용 건수를 지정한다(대용량 시험). */
    public Map<String, Object> seed(int dailyMeet, int dailyPhone) {
        boolean bulk = dailyMeet > DAILY_PER_KIND || dailyPhone > DAILY_PER_KIND;
        if (bulk && !db.isH2()) {
            throw new IllegalStateException("대용량 시딩(일배치 " + dailyMeet + "·" + dailyPhone + ")은 로컬 H2 에서만 허용한다 — 지금 대상: " + db.label());
        }
        // 시연 기본 — 전화 3번 한 건만 '보라미가 이미 STT 를 가진' 건(계획서 Q1)
        return seed(dailyMeet, dailyPhone, PERIODIC_PER_KIND,
                i -> i == PHONE_WITH_SOURCE_STT && dailyPhone >= PHONE_WITH_SOURCE_STT);
    }

    /** 성능 테스트용 Clean &amp; Seed — 정확히 접견 {@code meet} · 전화 {@code phone} 건을 어제 하루 ({@code [어제 00:00, 오늘 00:00)})에 고르게 만든다. */
    public Map<String, Object> seedPerf(int meet, int phone) {
        return seedPerf(meet, phone, 0);
    }

    /** 성능 시험용 시딩 — 전화 중 {@code sttPercent}% 는 보라미 기존 STT 를 채워 STT 를 건너뛰게(Bypass) 한다. */
    public Map<String, Object> seedPerf(int meet, int phone, int sttPercent) {
        if (meet + phone > PERF_MAX_TOTAL) {
            throw new IllegalArgumentException("성능 테스트 데이터는 최대 " + PERF_MAX_TOTAL + "건이다: " + (meet + phone));
        }
        if (sttPercent < 0 || sttPercent > 100) {
            throw new IllegalArgumentException("기 STT 비율은 0~100% 이어야 한다: " + sttPercent);
        }
        java.util.Set<Integer> withStt = sourceSttPicks(phone, sttPercent);
        Map<String, Object> out = seed(meet, phone, 0, withStt::contains);
        out.put("sourceSttPhones", withStt.size());
        return out;
    }

    /** 전화 {@code phone} 건 중 {@code percent}% 를 번호 전체에 고르게 고른다(1부터). */
    static java.util.Set<Integer> sourceSttPicks(int phone, int percent) {
        int n = (int) Math.round(phone * percent / 100d);
        java.util.Set<Integer> picks = new java.util.TreeSet<>();
        for (int k = 0; k < n; k++) {
            picks.add(Math.min(phone, 1 + (int) Math.floor((k + 0.5) * phone / n)));
        }
        return picks;
    }

    private Map<String, Object> seed(int dailyMeet, int dailyPhone, int periodicPerKind,
                                     java.util.function.IntPredicate withSourceStt) {
        if (dailyMeet < 0 || dailyPhone < 0) {
            throw new IllegalArgumentException("건수는 음수일 수 없다");
        }
        db.requireSimWritable("음성 시뮬레이션 데이터 생성");
        dataset.set(dailyMeet, dailyPhone);
        int meetCount = dailyMeet + periodicPerKind;
        int phoneCount = dailyPhone + periodicPerKind;
        boolean writeFiles = meetCount + phoneCount <= FILE_LIMIT;

        SqlTrace trace = new SqlTrace();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("db", db.label());
        out.put("target", db.target().name());
        out.put("dirsEnsured", dirs.ensureDirs());
        // ── DB — 한 트랜잭션. 커넥션은 여기서만 잡는다 ─────────────────────────────
        //   더미 오디오 생성·암호화·디스크 쓰기는 트랜잭션 안에서 하지 않는다 — 300건이면 수 초 동안 커넥션을
        //   붙잡는다. 쓸 파일은 목록으로 모았다가 커밋(커넥션 반납) 뒤에 쓴다. 파일 쓰기는 실패해도 예외 없이
        //   사유만 남기므로(writeDummy) 행과 파일의 원자성은 예전과 같다.
        int inmates = Math.max(meetCount, phoneCount);
        Path meetDir = dirs.xvarmOriginalDir(VoiceKind.MEET);
        Path phoneDir = dirs.xvarmOriginalDir(VoiceKind.PHONE);
        List<java.util.function.Supplier<Map<String, Object>>> fileJobs = new ArrayList<>();
        inTransaction(() -> seedRows(trace, out, fileJobs, dailyMeet, dailyPhone, meetCount, phoneCount, inmates,
                writeFiles, withSourceStt, meetDir, phoneDir));

        // ── 파일 — 커밋 뒤 ─────────────────────────────────────────────────────
        List<Map<String, Object>> files = new ArrayList<>(fileJobs.size());
        fileJobs.forEach(job -> files.add(job.get()));

        Map<String, Object> rows = new LinkedHashMap<>();
        rows.put("inmates", inmates);
        rows.put("meet", meetCount);
        rows.put("phone", phoneCount);
        rows.put("cmfi", meetCount);
        rows.put("xvarm", meetCount);
        out.put("rows", rows);
        out.put("files", files);
        out.put("filesSkipped", !writeFiles);
        out.put("dirs", Map.of("meet", slash(meetDir), "phone", slash(phoneDir)));
        out.put("tables", tables.describe());
        out.put("windows", Map.of(
                "daily", "접견 %d · 전화 %d (어제 00:00:00~23:59:59 에 고르게 · 자정 직후면 주기 창이 닿지 않는 앞까지)"
                        .formatted(dailyMeet, dailyPhone),
                "periodic", "접견 %s · 전화 %s (분 단위, 지금 기준)".formatted(
                        offsetText(VoiceKind.MEET), offsetText(VoiceKind.PHONE))));
        // 화면 팝업이 쓰는 건수 — 일배치용/주기용을 나눠 센다. rows 는 테이블별이라 이 구분이 나오지 않는다.
        out.put("counts", Map.of(
                "daily", Map.of("meet", dailyMeet, "phone", dailyPhone, "total", dailyMeet + dailyPhone),
                "periodic", Map.of("meet", periodicPerKind, "phone", periodicPerKind,
                        "total", periodicPerKind * 2,
                        "offsetMin", Map.of("meet", PERIODIC_OFFSET_MIN.get(VoiceKind.MEET),
                                "phone", PERIODIC_OFFSET_MIN.get(VoiceKind.PHONE))),
                "total", meetCount + phoneCount,
                "files", files.size()));
        trace.into(out);
        log.info("[Sim] 시뮬레이션 데이터 생성 — {} · 파일 {}개{} · SQL {}문장 · {}", rows, files.size(),
                writeFiles ? "" : " (대용량 — 더미 파일 생략)", trace.total, tables.describe());
        if (meetCount > 0) {
            // 전화는 동기화 폴더와 무관하다(ESB 전화 연계) — 접견만 알린다
            egovframework.unstructured.collector.mock.SimSeededEvent.publish(events,
                    new egovframework.unstructured.collector.mock.SimSeededEvent("SIM_SEED",
                            java.util.Set.of(egovframework.unstructured.collector.common.inbound.InboundKind.MEET), null, null,
                            egovframework.unstructured.collector.mock.DummyTarget.SIMULATOR));
        }
        return out;
    }

    /** 시딩의 DB 구간 — 스키마 확인 · SIM 행 정리 · 삽입. 쓸 더미 파일은 {@code fileJobs} 에 모으기만 한다. */
    private void seedRows(SqlTrace trace, Map<String, Object> out,
                          List<java.util.function.Supplier<Map<String, Object>>> fileJobs,
                          int dailyMeet, int dailyPhone, int meetCount, int phoneCount, int inmates, boolean writeFiles,
                          java.util.function.IntPredicate withSourceStt, Path meetDir, Path phoneDir) {
        out.put("ensured", ensureXvarmMockTables(trace));
        Map<String, Object> cleaned = cleanRows(trace);
        out.put("cleaned", cleaned);

        LocalDateTime now = LocalDateTime.now().withNano(0);
        Timestamp ts = Timestamp.valueOf(now);
        int guardMin = midnightGuardMin();
        // 특이수용자 — 접견·전화가 같은 사람(001~)을 쓴다. 코드는 1/2/3/0/5 를 돌려 가며 준다
        List<Object[]> inmateRows = new ArrayList<>();
        for (int i = 1; i <= inmates; i++) {
            // 001 만 마약(1) — 나머지는 2/3/0/5 를 돌린다(코드 필터 테스트가 001 하나만 기대한다)
            String code = i == 1 ? SPECL_CODES[0] : SPECL_CODES[1 + ((i - 2) % (SPECL_CODES.length - 1))];
            inmateRows.add(new Object[] {corrNo(i), 1, code, "A01", "20260101", null, ts, USR, ts, USR});
        }
        batch(trace, "INSERT INTO " + tables.imscPtprDt()
                + " (CORR_NO, PTCR_PRSR_DTL_SN, SPECL_MNG_SE_CD, PTCR_PRSR_SE_CD, PTCR_PRSR_APNT_YMD, PTCR_PRSR_RMV_YMD,"
                + "  CRT_DT, CRT_USR_ID, MDFCN_DT, MDFCN_USR_ID) VALUES (?,?,?,?,?,?,?,?,?,?)", inmateRows);

        // 접견 — re → im → sm → xvarm
        for (int i = 1; i <= meetCount; i++) {
            LocalDateTime at = occurredAt(now, i, dailyMeet, VoiceKind.MEET, guardMin);
            Timestamp crt = Timestamp.valueOf(at);
            String fileNm = meetFileName(i);
            Path file = meetDir.resolve(fileNm);
            String cmfi = "SIMCMFI" + (i < 10000 ? "%04d".formatted(i) : String.valueOf(i));
            String doc = "SIMDOC" + (i < 10000 ? "%04d".formatted(i) : String.valueOf(i));
            exec(trace, "INSERT INTO " + tables.smsmCmfiBs()
                    + " (CMMN_FILE_ID, DOC_ID, FILE_NM, CORR_WRK_SE_CD, FILE_TY_CD, REG_DT, RPRS_YN, CMMN_FILE_ENC_YN, DEL_YN,"
                    + "  CRT_DT, CRT_USR_ID, MDFCN_DT, MDFCN_USR_ID) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    cmfi, doc, fileNm, "01", "A", crt, "Y", i == MEET_UNENCRYPTED ? "N" : "Y", "N", crt, USR, crt, USR);
            exec(trace, "INSERT INTO " + tables.asysContentElement() + " (ELEMENTID, FILEKEY) VALUES (?,?)",
                    doc, slash(file));
            exec(trace, "INSERT INTO " + tables.rerdTfinDs()
                    + " (TARE_FILE_NO, CORR_INSTT_CD, ADNC_SE_CD, RCPT_YMD, RCPT_SN, CORR_NO, ADNC_YMD,"
                    + "  TBLT_RECRD_FILE_ID, TBLT_VTR_FILE_ID, TARE_FILE_NM, TARE_BGNG_HMS, TARE_END_HMS, TARE_FILE_MG_VL, TARE_FLPTH_NM,"
                    + "  DEL_YN, RECRD_FILE_DEL_YN, RECRD_BKUP_FILE_DEL_YN, CRT_DT, CRT_USR_ID, MDFCN_DT, MDFCN_USR_ID)"
                    + " VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    meetKey(i), "CI00001", "1", ymd(at), i, corrNo(i), ymd(at),   // 접견구분 1(일반 예약) · 녹음 ID = 공통파일(v5)
                    cmfi, "SIMTRCD" + (i < 10000 ? "%04d".formatted(i) : String.valueOf(i)), fileNm, hms(at), hms(at.plusMinutes(10)), "1024",
                    fitPath(slash(meetDir), TARE_FLPTH_MAX),
                    "N", "N", "N", crt, USR, crt, USR);
            if (writeFiles) {
                String key = meetKey(i);
                boolean encrypted = i != MEET_UNENCRYPTED;
                fileJobs.add(() -> writeDummy(file, "m4a", key, encrypted));
            }
        }

        // 전화 — im 통화내역 → im 특이수용자
        for (int i = 1; i <= phoneCount; i++) {
            LocalDateTime at = occurredAt(now, i, dailyPhone, VoiceKind.PHONE, guardMin);
            Timestamp crt = Timestamp.valueOf(at);
            String fileNm = phoneFileName(i);
            Path file = phoneDir.resolve(fileNm);
            String sttPath = null;
            if (withSourceStt.test(i)) {
                Path stt = phoneDir.resolve("mock_phone_" + seq(i) + ".stt.txt");
                fileJobs.add(() -> writeText(stt, "(보라미 기존 STT / 시뮬레이션) 여보세요 저 김수용입니다. 어머니 잘 계시죠.\n"
                        + "연락처 010-9876-5432 로 전화 주세요. 주민번호는 900101-1234567 입니다.\n"));
                sttPath = slash(stt);
            }
            exec(trace, "INSERT INTO " + tables.imphUcdrDs()
                    + " (VRFC_ESTL_ID, PCALL_KND_CD, TELP_USR_SCPT_SE_CD, CORR_NO, TELP_LST_SE_CD, RCVER_NM, ACQT_RLTNS_NM, INTRL_TELNO,"
                    + "  TELP_PCALL_BGNG_DT, TELP_PCALL_RSPNS_DT, TELP_PCALL_END_DT, TELP_PCALL_TIME, TELP_RSPNS_TIME, TELP_PCALL_RSPNS_YN,"
                    + "  TELP_PCALL_OCRN_AMT, TELP_PCALL_RECRD_YN, TELP_PTCR_PRSR_YN, TELP_PTCR_PRSR_TCNT, CORR_INSTT_CD, TELP_USE_PLACE_NM,"
                    + "  TELP_RECRD_FLPTH_NM, TELP_RECRD_FILE_NM, TELP_RECRD_FILE_ID, TELP_STT_FLPTH_NM, DEL_DT,"
                    + "  CRT_DT, CRT_USR_ID, MDFCN_DT, MDFCN_USR_ID)"
                    + " VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    phoneKey(i), "P001", "01", corrNo(i), "L001", "(시뮬레이션)수신자" + i, "(시뮬레이션)관계", "000-0000-000" + i,
                    dt14(at), dt14(at.plusSeconds(5)), dt14(at.plusMinutes(3)), 180, 5, "Y",
                    0, "Y", props.source().flag().ptcrYes(), 1, "CI00001", "(시뮬레이션)전화실",
                    slash(phoneDir), fileNm, "SIMPHONEKEY" + (i < 10000 ? "%04d".formatted(i) : String.valueOf(i)), sttPath, null,
                    crt, USR, crt, USR);
            if (writeFiles) {
                String key = phoneKey(i);
                fileJobs.add(() -> writeDummy(file, "wav", key, true));
            }
        }

    }

    /** DB 작업을 한 트랜잭션으로 — 끝나면 커밋하고 커넥션을 바로 반납한다. 예외면 롤백. */
    private void inTransaction(Runnable work) {
        new TransactionTemplate(txManager).executeWithoutResult(status -> work.run());
    }

    // ── 초기화 ────────────────────────────────────────────────────────────

    /** Complete Clean — SIM 행 일괄 삭제 + 원본 스토리지의 더미 파일 삭제. */
    public Map<String, Object> clean() {
        db.requireSimWritable("음성 시뮬레이션 데이터 초기화");
        SqlTrace trace = new SqlTrace();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("db", db.label());
        out.put("dirsEnsured", dirs.ensureDirs());
        Map<String, Object> cleaned = new LinkedHashMap<>();
        inTransaction(() -> cleaned.putAll(cleanRows(trace)));
        Map<String, Integer> filesDeleted = deleteDummyFiles();   // 커밋 뒤 — 파일 삭제 동안 커넥션을 잡지 않는다
        out.put("cleaned", cleaned);
        out.put("filesDeleted", filesDeleted);
        // 화면 팝업이 쓰는 합계. 테이블이 없어 건너뛴 항목("skip: …")은 숫자가 아니므로 빼고 센다.
        out.put("counts", Map.of(
                "dbRows", cleaned.values().stream().filter(Integer.class::isInstance).mapToInt(v -> (Integer) v).sum(),
                "dummyFiles", filesDeleted.values().stream().mapToInt(Integer::intValue).sum()));
        trace.into(out);
        log.info("[Sim] 시뮬레이션 데이터 초기화 — {}", out);
        return out;
    }

    /** SIM 접두 행만 지운다 — 자식(xvarm·sm·re·im 통화) → 부모(im 수용자). 테이블이 없으면(REAL 인데 미구축) 사유만 남긴다. */
    private Map<String, Object> cleanRows(SqlTrace trace) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("xvarm", safeDelete(trace, tables.asysContentElement(), "ELEMENTID LIKE 'SIMDOC%'"));
        m.put("cmfi", safeDelete(trace, tables.smsmCmfiBs(), "CMMN_FILE_ID LIKE 'SIMCMFI%'"));
        m.put("meet", safeDelete(trace, tables.rerdTfinDs(), "TARE_FILE_NO LIKE 'SIM-MEET-%'"));
        m.put("phone", safeDelete(trace, tables.imphUcdrDs(), "VRFC_ESTL_ID LIKE 'SIM-PHONE-%'"));
        m.put("inmates", safeDelete(trace, tables.imscPtprDt(), "CORR_NO LIKE 'SIM%'"));
        return m;
    }

    private Object safeDelete(SqlTrace trace, String table, String where) {
        String sql = "DELETE FROM " + table + " WHERE " + where;
        try {
            trace.add(sql);
            return jdbc.update(sql);
        } catch (Exception e) {
            String msg = rootMessage(e);
            trace.mark("-- ↑ 실패(건너뜀): " + msg);
            log.warn("[Sim] 삭제 건너뜀 — {} ({})", table, msg);
            return "skip: " + msg;
        }
    }

    /** 원본 스토리지의 더미 파일({@code mock_meet_*} · {@code mock_phone_*})을 지운다. 우리가 만든 이름만 — 남의 파일은 손 대지 않는다. */
    private Map<String, Integer> deleteDummyFiles() {
        Map<String, Integer> m = new LinkedHashMap<>();
        for (VoiceKind k : VoiceKind.values()) {
            Path dir = dirs.xvarmOriginalDir(k);
            String prefix = k == VoiceKind.MEET ? "mock_meet_" : "mock_phone_";
            int n = 0;
            if (Files.isDirectory(dir)) {
                try (Stream<Path> s = Files.list(dir)) {
                    for (Path f : s.filter(Files::isRegularFile)
                            .filter(f -> f.getFileName().toString().startsWith(prefix)).toList()) {
                        Files.deleteIfExists(f);
                        n++;
                    }
                } catch (IOException e) {
                    log.warn("[Sim] 더미 파일 삭제 실패 — {} ({})", dir, e.getMessage());
                }
            }
            m.put(k.name(), n);
        }
        return m;
    }

    // ── XVARM MOCK 테이블 ──────────────────────────────────────────────────

    /** 개발계 PostgreSQL 에 누락된 공통파일기본·XVARM 테이블을 만든다(CREATE … IF NOT EXISTS). */
    public String ensureXvarmMockTables() {
        return ensureXvarmMockTables(null);
    }

    /** 위와 같되, 실행한 DDL 을 화면용 SQL 목록에 같이 남긴다. */
    private String ensureXvarmMockTables(SqlTrace trace) {
        if (!tables.isXvarmMock()) {
            return "REAL 모드 — 실 테이블(" + tables.smsmCmfiBs() + " · " + tables.asysContentElement() + ")을 그대로 쓴다";
        }
        if (db.isH2()) {
            return "H2 — schema-borami-mock.sql 이 이미 만든 평평한 테이블을 쓴다";
        }
        if (!db.isPostgres()) {
            throw new IllegalStateException("XVARM MOCK 테이블 자동 생성은 PostgreSQL(개발계)만 지원한다 — 현재 " + db.label());
        }
        String sm = tables.smsmSchema();
        String xv = tables.xvarmSchema();
        String ddl;
        try {
            ddl = new String(new ClassPathResource("sql/xvarm_mock_tables_postgres.sql").getInputStream().readAllBytes(),
                    StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("DDL 리소스를 읽지 못했다: sql/xvarm_mock_tables_postgres.sql", e);
        }
        // 주석을 먼저 걷어낸 뒤 세미콜론으로 문장을 나눈다 — 주석 안의 세미콜론이 문장을 쪼개던 문제
        StringBuilder body = new StringBuilder();
        ddl.replace("__SM__", sm).replace("__XVARM__", xv).lines().forEach(l -> {
            int c = l.indexOf("--");
            body.append(c >= 0 ? l.substring(0, c) : l).append('\n');
        });
        int n = 0;
        for (String stmt : body.toString().split(";")) {
            String sql = stmt.trim();
            if (sql.isEmpty()) {
                continue;
            }
            if (trace != null) {
                trace.add(sql);
            }
            jdbc.execute(sql);
            n++;
        }
        String msg = "PostgreSQL — %s.tb_smsm_cmfi_bs · %s.asyscontentelement 확인/생성 (%d문장)".formatted(sm, xv, n);
        log.info("[Sim] {}", msg);
        return msg;
    }

    // ── SQL 트레이스 ──────────────────────────────────────────────────────

    /** 바인딩 실행 + 화면용 SQL 기록. */
    private void exec(SqlTrace trace, String sql, Object... args) {
        trace.add(sql, args);
        jdbc.update(sql, args);
    }

    /** 배치 실행 + 화면용 SQL 기록(행마다 한 문장으로 풀어 적는다). */
    private void batch(SqlTrace trace, String sql, List<Object[]> rows) {
        for (Object[] r : rows) {
            trace.add(sql, r);
        }
        jdbc.batchUpdate(sql, rows);
    }

    /** 시딩에 쓴 SQL 을 화면에 보여 주기 위해 모아 둔다. */
    private static final class SqlTrace {

        private static final java.time.format.DateTimeFormatter TS_FMT =
                java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

        /** 같은 (동사, 테이블) 로 묶은 한 덩어리 — 대표 문장 1건과 전체 건수. */
        private static final class Group {
            final String sample;
            int count;
            String note;

            Group(String sample) {
                this.sample = sample;
            }
        }

        /** 삽입 순서를 지키는 묶음 — 키는 "INSERT INTO im.TB_IMSC_PTPR_DT" 처럼 동사+테이블. */
        private final Map<String, Group> groups = new LinkedHashMap<>();
        private int total;

        void add(String sql, Object... args) {
            total++;
            String one = sql.replaceAll("\s+", " ").trim();
            Group g = groups.computeIfAbsent(key(one), k -> new Group(render(one, args)));
            g.count++;
        }

        /** 마지막 묶음에 붙는 메모(실패 사유 등). 총 건수에는 넣지 않는다. */
        void mark(String note) {
            groups.values().stream().reduce((a, b) -> b).ifPresent(g -> g.note = note);
        }

        /** 화면에 뿌릴 줄을 만든다 — 테이블 종류별 대표 1건 과 요약 주석. */
        void into(Map<String, Object> out) {
            List<String> lines = new ArrayList<>();
            for (Group g : groups.values()) {
                lines.add(g.sample);
                if (g.count > 1) {
                    lines.add("-- (해당 테이블 %d건 중 1건 표시 / %d건 생략)".formatted(g.count, g.count - 1));
                }
                if (g.note != null) {
                    lines.add(g.note);
                }
            }
            out.put("sqls", List.copyOf(lines));
            out.put("sqlTotal", total);
            out.put("sqlGroups", groups.size());
            out.put("sqlTruncated", total > groups.size());
        }

        /** 묶음 키 — 동사와 테이블명까지만 자른다. */
        private static String key(String one) {
            for (String verb : new String[] {"INSERT INTO ", "DELETE FROM ", "UPDATE "}) {
                if (one.regionMatches(true, 0, verb, 0, verb.length())) {
                    int from = verb.length();
                    int end = one.length();
                    for (int i = from; i < end; i++) {
                        char c = one.charAt(i);
                        if (c == ' ' || c == '(') {
                            end = i;
                            break;
                        }
                    }
                    return one.substring(0, verb.length()) + one.substring(from, end);
                }
            }
            return one;
        }

        private static String render(String sql, Object... args) {
            String one = sql.replaceAll("\\s+", " ").trim();
            StringBuilder sb = new StringBuilder(one.length() + 64);
            int ai = 0;
            for (int i = 0; i < one.length(); i++) {
                char c = one.charAt(i);
                if (c == '?' && ai < args.length) {
                    sb.append(literal(args[ai++]));
                } else {
                    sb.append(c);
                }
            }
            return sb.append(';').toString();
        }

        private static String literal(Object v) {
            if (v == null) {
                return "NULL";
            }
            if (v instanceof Number || v instanceof Boolean) {
                return String.valueOf(v);
            }
            if (v instanceof Timestamp t) {
                // toString() 은 'T' 를 끼우고 초가 0이면 떨어뜨린다 — 붙여 넣어 쓸 수 있게 고정 형식으로 적는다
                return "TIMESTAMP '" + TS_FMT.format(t.toLocalDateTime()) + "'";
            }
            return "'" + String.valueOf(v).replace("'", "''") + "'";
        }
    }

    // ── 내부 ──────────────────────────────────────────────────────────────

    /** i 번째 건의 발생 시각. */
    static LocalDateTime occurredAt(LocalDateTime now, int i, int daily, VoiceKind kind, int guardMin) {
        LocalDateTime today = now.toLocalDate().atStartOfDay();
        if (i <= daily) {
            LocalDateTime yesterday = today.minusDays(1);
            // 끝 — 보통 23:59:59. 자정 직후면 주기 창이 닿지 않는 '지금-guard' 앞까지
            LocalDateTime end = today.minusSeconds(1);
            LocalDateTime guard = now.minusMinutes(guardMin).minusSeconds(1);
            if (guard.isBefore(end)) {
                end = guard;
            }
            // 마지막 건이 끝에 닿도록 (daily-1) 등분한다. 1건이면 00:00:00.
            long span = Math.max(0L, Duration.between(yesterday, end).getSeconds());
            long sec = daily <= 1 ? 0 : ((long) (i - 1) * span) / (daily - 1);
            return yesterday.plusSeconds(sec);
        }
        int[] offsets = PERIODIC_OFFSET_MIN.get(kind);
        int k = Math.min(i - daily, offsets.length);            // 1, 2
        LocalDateTime at = now.minusMinutes(offsets[k - 1]);
        // 자정을 넘기면 당일 00:00 으로 올린다 — 오래된 건(k 가 큰 쪽)이 앞서도록 초 단위로 벌린다
        LocalDateTime floor = today.plusSeconds(offsets.length - k);
        return at.isBefore(floor) ? floor : at;
    }

    /** 자정 직후 일배치용 건을 당기는 여유 — 주기 창이 거슬러 갈 수 있는 최대 분(lag, 시험은 최대 20) + 10분. */
    private int midnightGuardMin() {
        return Math.max(20, props.batch().periodicLagMin()) + 10;
    }

    /** "지금-6분 / 지금-18분" 처럼 트랙의 주기배치 오프셋을 읽을 수 있게 적는다. */
    private static String offsetText(VoiceKind kind) {
        int[] o = PERIODIC_OFFSET_MIN.get(kind);
        StringBuilder sb = new StringBuilder();
        for (int m : o) {
            sb.append(sb.length() == 0 ? "" : " / ").append("지금-").append(m).append("분");
        }
        return sb.toString();
    }

    /** 세 자리를 넘는 대용량은 자릿수를 늘린다 — 키 형식은 시연 10건(SIM-MEET-001…)과 같다. */
    private static String seq(int i) { return i < 1000 ? "%03d".formatted(i) : "%05d".formatted(i); }

    /** 녹취파일경로명({@code TARE_FLPTH_NM}) 컬럼 길이 — 테이블 정의서 VARCHAR(100). */
    public static final int TARE_FLPTH_MAX = 100;

    /** 경로를 컬럼 길이에 맞춘다 — 넘치면 뒤쪽(폴더 이름이 보이는 쪽)만 남기고 앞에 {@code …} 를 붙인다. */
    public static String fitPath(String path, int max) {
        if (path == null || path.length() <= max) {
            return path;
        }
        return "…" + path.substring(path.length() - (max - 1));
    }

    public static String corrNo(int i) { return "SIM%014d".formatted(i); }
    public static String meetKey(int i) { return "SIM-MEET-" + seq(i); }
    public static String phoneKey(int i) { return "SIM-PHONE-" + seq(i); }
    public static String meetFileName(int i) { return "mock_meet_" + seq(i) + ".m4a"; }
    public static String phoneFileName(int i) { return "mock_phone_" + seq(i) + ".wav"; }

    private static String ymd(LocalDateTime t) { return "%04d%02d%02d".formatted(t.getYear(), t.getMonthValue(), t.getDayOfMonth()); }
    private static String hms(LocalDateTime t) { return "%02d%02d%02d".formatted(t.getHour(), t.getMinute(), t.getSecond()); }
    private static String dt14(LocalDateTime t) { return ymd(t) + hms(t); }
    private static String slash(Path p) { return p.toAbsolutePath().normalize().toString().replace('\\', '/'); }

    private int count(String table, String where) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE " + where, Integer.class);
        return n == null ? 0 : n;
    }

    /** XVARM 원본 스토리지의 더미 파일 — 메타가 말하는 그대로 만든다. */
    private Map<String, Object> writeDummy(Path file, String kind, String key, boolean encrypted) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("path", slash(file));
        byte[] plain = SilentWav.of(dataset.wavSeconds());
        boolean enc = false;
        byte[] body = plain;
        if (encrypted && modeState.decrypt() == VoiceProperties.DecryptMode.REAL) {
            byte[] c = tryEncrypt(plain, file);
            enc = c != plain;
            body = c;
        }
        try {
            Files.createDirectories(file.getParent());
            Files.write(file, body);
            m.put("bytes", body.length);
            m.put("encrypted", enc);
            m.put("written", true);
        } catch (IOException e) {
            m.put("written", false);
            m.put("error", e.getMessage());
            log.warn("[Sim] 더미 파일 생성 실패 — {} ({})", file, e.getMessage());
        }
        return m;
    }

    /** 설정된 키로 암호화한다. 못 하면 원본을 그대로 돌려준다(사유는 경고로 남긴다). */
    private byte[] tryEncrypt(byte[] plain, Path file) {
        String keyPath = props.decrypt().rvsKeyPath();
        if (!org.springframework.util.StringUtils.hasText(keyPath)) {
            log.warn("[Sim] 복호화 REAL 인데 키 경로가 없어 평문으로 둡니다 — voice.decrypt.rvs-key-path ({})",
                    file.getFileName());
            return plain;
        }
        try {
            return egovframework.unstructured.collector.common.decrypt.MediaDecryptor
                    .fromKeyFile(Path.of(keyPath.trim())).encrypt(plain);
        } catch (Exception e) {
            log.warn("[Sim] 더미 암호화 실패 — 평문으로 둡니다 — {} ({})", file.getFileName(), e.getMessage());
            return plain;
        }
    }

    private Map<String, Object> writeText(Path file, String content) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("path", slash(file));
        try {
            Files.createDirectories(file.getParent());
            byte[] body = content.getBytes(StandardCharsets.UTF_8);
            Files.write(file, body);
            m.put("bytes", body.length);
            m.put("written", true);
        } catch (IOException e) {
            m.put("written", false);
            m.put("error", e.getMessage());
            log.warn("[Sim] 더미 파일 생성 실패 — {} ({})", file, e.getMessage());
        }
        return m;
    }

    private Map<String, Object> fileStatus() {
        Map<String, Object> m = new LinkedHashMap<>();
        for (VoiceKind k : VoiceKind.values()) {
            Path dir = dirs.xvarmOriginalDir(k);
            List<String> names = new ArrayList<>();
            if (Files.isDirectory(dir)) {
                try (Stream<Path> s = Files.list(dir)) {
                    s.filter(Files::isRegularFile).map(f -> f.getFileName().toString()).sorted().forEach(names::add);
                } catch (IOException ignored) {
                    // 목록을 못 읽으면 빈 목록 — 상태 조회가 실패를 만들면 안 된다
                }
            }
            String prefix = k == VoiceKind.MEET ? "mock_meet_" : "mock_phone_";
            List<String> mine = names.stream().filter(n -> n.startsWith(prefix)).toList();
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("dir", slash(dir));
            d.put("exists", Files.isDirectory(dir));
            d.put("count", mine.size());
            d.put("names", mine);
            m.put(k.name(), d);
        }
        return m;
    }

    private static String rootMessage(Throwable t) {
        Throwable cur = t;
        while (cur.getCause() != null && cur.getCause() != cur) {
            cur = cur.getCause();
        }
        String s = cur.getMessage();
        return s == null ? cur.getClass().getSimpleName() : s.replaceAll("\\s+", " ").trim();
    }
}
