package egovframework.unstructured.collector.image.seed;

import egovframework.unstructured.collector.common.config.BoramiTableNames;
import egovframework.unstructured.collector.common.config.DbKindDetector;
import egovframework.unstructured.collector.common.config.VoiceDirState;
import egovframework.unstructured.collector.common.config.VoiceProperties;
import egovframework.unstructured.collector.common.decrypt.MediaDecryptor;
import egovframework.unstructured.collector.common.util.SampleImage;
import egovframework.unstructured.collector.image.store.ImageFileStore;
import egovframework.unstructured.collector.image.store.InmatePhotoRepository;
import egovframework.unstructured.collector.voice.source.TestDataSeeder;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/** 수용자 이미지 시험 데이터 — 보라미 2테이블 행(사진 원장 · 공통파일기본) + FXT 원본 폴더의 더미 사진(기본 평문). */
@Log4j2
@Service
@RequiredArgsConstructor
public class TestImageSeeder {

    public static final String PREFIX = "FXTIMG";
    private static final String FILE_PREFIX = "FXTIMGF";
    private static final String DOC_PREFIX = "FXTIMGD";
    private static final String USR = "fxtadm";
    /** 한 번에 만드는 최대 수용자 수 — 부하 검증용(보라미 2테이블 · 수용자마다 사진 3행 · 더미 파일 1개씩). */
    public static final int MAX = 5000;

    private final JdbcTemplate jdbc;
    private final PlatformTransactionManager txManager;
    private final BoramiTableNames tables;
    private final DbKindDetector db;
    private final VoiceDirState dirs;
    private final VoiceProperties props;
    private final TestDataSeeder voiceSeeder;
    private final InmatePhotoRepository photos;
    private final ImageFileStore store;

    /** 생성 알림 — 보라미가 동기화 폴더에 넣어 줄 파일을 흉내 낸다({@code TestInboundSync}). 시험이 직접 만들면 없다. */
    private org.springframework.context.ApplicationEventPublisher events;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setEvents(org.springframework.context.ApplicationEventPublisher events) {
        this.events = events;
    }

    /** 마지막 시딩의 원문 해시 — 교정번호 → SHA-256. 저장된 사진과 비교한다. */
    private final Map<String, String> plainSha = new ConcurrentHashMap<>();

    public static String corrNo(int i) {
        return PREFIX + "%05d".formatted(i);
    }

    /** 더미 원본 폴더의 사진 자리 — 원문 해시 대조용 원본(동기화 폴더 파일은 동기화 흉내가 따로 넣는다). */
    public Path originalDir() {
        return voiceSeeder.originalDir().resolve("image");
    }

    /** 만든다 — 기존 FXT 이미지 데이터를 먼저 지운다. */
    public Map<String, Object> seed(int count) {
        if (count < 1 || count > MAX) {
            throw new IllegalArgumentException("수용자 이미지 시험 데이터는 1~" + MAX + "명입니다: " + count);
        }
        db.requireTestWritable("사진 시험 데이터 생성");
        Map<String, Object> cleaned = clean();
        String ensured = voiceSeeder.ensureCommonFileRefTable();   // 개발계 REF_DEV — 공통파일기본 표가 없으면 만든다
        Timestamp now = Timestamp.valueOf(LocalDateTime.now().withNano(0));
        Path dir = originalDir();
        // 사진 평문 정책(image.decrypt=SKIP · 기본)이면 평문 · 메타 'N' · 이름 .jpg.
        MediaDecryptor enc = store.photosEncrypted() ? encryptor() : null;

        List<Object[]> images = new ArrayList<>();
        List<Object[]> cmfi = new ArrayList<>();
        List<Object[]> inmates = new ArrayList<>();        // 수용자기본 — 운영 조회(현재 수용자만)가 집도록 수용상태 Y
        Map<Path, String> files = new LinkedHashMap<>();   // 커밋 뒤에 쓸 파일 → 교정번호
        for (int i = 1; i <= count; i++) {
            String corr = corrNo(i);
            inmates.add(new Object[] {corr, "Y", now, now});
            for (int sn = 1; sn <= 3; sn++) {
                String fid = FILE_PREFIX + "%05d%d".formatted(i, sn);
                images.add(new Object[] {corr, sn, sn == 3 ? "2" : "1", fid, now, USR, now, USR});
                if (sn <= 2) {
                    String doc = DOC_PREFIX + "%05d%d".formatted(i, sn);
                    cmfi.add(new Object[] {fid, doc, corr + "_" + sn + ".jpg", "01", "A", now, "Y", enc != null ? "Y" : "N", "N",
                            now, USR, now, USR});
                    if (sn == 2) {
                        // 최신 사진만 파일을 둔다 — 파이프라인이 받는 것은 이것뿐이다
                        files.put(dir.resolve(corr + "_" + sn + (enc != null ? ".jpg.enc" : ".jpg")), corr);
                    }
                }
            }
        }
        new TransactionTemplate(txManager).executeWithoutResult(st -> {
            jdbc.batchUpdate("INSERT INTO " + tables.irimBsifDs()
                    + " (CORR_NO, IMAGE_SN, IMAGE_SE_CD, IMAGE_CMMN_FILE_ID, CRT_DT, CRT_USR_ID, MDFCN_DT, MDFCN_USR_ID)"
                    + " VALUES (?,?,?,?,?,?,?,?)", images);
            jdbc.batchUpdate("INSERT INTO " + tables.smsmCmfiBs()
                    + " (CMMN_FILE_ID, DOC_ID, FILE_NM, CORR_WRK_SE_CD, FILE_TY_CD, REG_DT, RPRS_YN, CMMN_FILE_ENC_YN, DEL_YN,"
                    + "  CRT_DT, CRT_USR_ID, MDFCN_DT, MDFCN_USR_ID) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)", cmfi);
            jdbc.batchUpdate("INSERT INTO " + tables.irimPrbsBs()
                    + " (CORR_NO, ACMD_STTUS_CD, CRT_DT, MDFCN_DT) VALUES (?,?,?,?)", inmates);
        });

        // ── 파일 — 커밋 뒤(커넥션을 잡고 암호화·쓰기를 하지 않는다) ──
        plainSha.clear();
        int written = 0;
        try {
            Files.createDirectories(dir);
            for (Map.Entry<Path, String> f : files.entrySet()) {
                byte[] plain = SampleImage.jpeg(f.getValue());
                plainSha.put(f.getValue(), sha256(plain));
                Files.write(f.getKey(), enc == null ? plain : enc.encrypt(plain));
                written++;
            }
        } catch (Exception e) {
            throw new IllegalStateException("더미 사진을 쓰지 못했다 — " + dir + " (" + e.getMessage() + ")", e);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("inmates", count);
        out.put("imageRows", images.size());
        out.put("cmfiRows", cmfi.size());
        out.put("files", written);
        out.put("encrypted", enc != null);
        out.put("originalDir", slash(dir));
        out.put("db", db.label());
        out.put("tables", Map.of("image", tables.irimBsifDs(), "cmfi", tables.smsmCmfiBs()));
        out.put("ensured", ensured);
        out.put("cleanedBefore", cleaned.get("counts"));
        log.info("[ImageSeeder] 생성 — 수용자 {}명 · 이미지 {}행 · 파일 {}개{} · {}", count, images.size(), written,
                enc != null ? "(암호화)" : "", db.label());
        egovframework.unstructured.collector.fixture.TestSeededEvent.publish(events,
                new egovframework.unstructured.collector.fixture.TestSeededEvent("IMAGE_FXT",
                        java.util.Set.of(egovframework.unstructured.collector.common.inbound.InboundKind.PHOTO), null, null,
                        egovframework.unstructured.collector.fixture.TestTarget.SEEDER));
        return out;
    }

    /** 지운다 — FXT 행(보라미 2테이블 · Admin 매핑) · 더미 원본 · 저장된 FXT 사진. 실제 수용자 행은 손대지 않는다. */
    public Map<String, Object> clean() {
        db.requireTestWritable("사진 시험 데이터 초기화");
        Map<String, Object> counts = new LinkedHashMap<>();
        new TransactionTemplate(txManager).executeWithoutResult(st -> {
            counts.put("imageRows", safeDelete(tables.irimBsifDs(), "CORR_NO LIKE '" + PREFIX + "%'"));
            counts.put("inmateRows", safeDelete(tables.irimPrbsBs(), "CORR_NO LIKE '" + PREFIX + "%'"));
            counts.put("cmfiRows", safeDelete(tables.smsmCmfiBs(), "CMMN_FILE_ID LIKE '" + FILE_PREFIX + "%'"));
        });
        try {
            counts.put("photoRows", photos.deleteByPrefix(PREFIX));
        } catch (Exception e) {
            counts.put("photoRows", "skip: " + e.getMessage());   // Admin DB 에 매핑 테이블이 아직 없을 수 있다
        }
        counts.put("originalFiles", deleteFiles(originalDir(), PREFIX));
        int saved = 0;
        Path out = store.outputRoot();
        if (Files.isDirectory(out)) {
            try (Stream<Path> s = Files.list(out)) {
                for (Path d : s.filter(p -> p.getFileName().toString().startsWith(PREFIX)).toList()) {
                    saved += store.deleteCorrDir(d.getFileName().toString());
                }
            } catch (IOException e) {
                log.warn("[ImageSeeder] 저장 사진 정리 실패 — {} ({})", out, e.getMessage());
            }
        }
        counts.put("savedFiles", saved);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("counts", counts);
        m.put("db", db.label());
        log.info("[ImageSeeder] 정리 — {}", counts);
        return m;
    }

    /** 남아 있는 FXT 수용자 — 보라미 사진 원장({@code TB_IRIM_BSIF_DS})의 FXT 교정번호. */
    public List<String> seededCorrNos() {
        try {
            return jdbc.queryForList("SELECT DISTINCT CORR_NO FROM " + tables.irimBsifDs() + " WHERE CORR_NO LIKE ? ORDER BY CORR_NO",
                    String.class, PREFIX + "%");
        } catch (Exception e) {
            return List.of();
        }
    }

    /** 남아 있는 FXT 현황 — 수용자 수 · 매핑 행 수. 화면이 [기존 데이터로 재실행] 을 열지 정한다. */
    public Map<String, Object> residual() {
        Map<String, Object> m = new LinkedHashMap<>();
        try {
            m.put("inmates", jdbc.queryForObject("SELECT COUNT(DISTINCT CORR_NO) FROM " + tables.irimBsifDs()
                    + " WHERE CORR_NO LIKE ?", Long.class, PREFIX + "%"));
        } catch (Exception e) {
            m.put("inmates", 0L);
        }
        try {
            m.put("mapped", photos.countByPrefix(PREFIX));
        } catch (Exception e) {
            m.put("mapped", null);   // Admin DB 에 매핑 테이블이 아직 없을 수 있다
        }
        return m;
    }

    /** 저장된 사진이 원문과 같은가 — 교정번호 → 일치 여부. FXT 이 아닌 수용자는 없다. */
    public Map<String, Boolean> verifyPlain(Map<String, String> savedPaths) {
        Map<String, Boolean> out = new LinkedHashMap<>();
        savedPaths.forEach((corr, path) -> {
            String want = expectedSha(corr);
            if (want == null) {
                return;
            }
            try {
                out.put(corr, want.equals(sha256(Files.readAllBytes(Path.of(path)))));
            } catch (Exception e) {
                out.put(corr, false);
            }
        });
        return out;
    }

    /** 원문 해시 — 시딩 때 기억한 값, 없으면(수집기가 다시 떴다) 교정번호로 더미 원문을 다시 만들어 잰다. */
    private String expectedSha(String corr) {
        String want = plainSha.get(corr);
        // DMYIMG(대시보드 더미)도 같은 더미 원문(SampleImage.jpeg(교정번호))을 쓴다 — 대시보드용 검증이 원문을 대조한다
        if (want != null || !(corr.startsWith(PREFIX) || corr.startsWith("DMYIMG"))) {
            return want;
        }
        try {
            want = sha256(SampleImage.jpeg(corr));
            plainSha.put(corr, want);
            return want;
        } catch (Exception e) {
            return null;
        }
    }

    private Object safeDelete(String table, String where) {
        try {
            return jdbc.update("DELETE FROM " + table + " WHERE " + where);
        } catch (Exception e) {
            return "skip: " + e.getMessage();   // 테이블이 아직 없다(개발계 REF_DEV 첫 실행)
        }
    }

    private static int deleteFiles(Path dir, String prefix) {
        if (!Files.isDirectory(dir)) {
            return 0;
        }
        int n = 0;
        try (Stream<Path> s = Files.list(dir)) {
            for (Path f : s.filter(p -> p.getFileName().toString().startsWith(prefix)).toList()) {
                Files.deleteIfExists(f);
                n++;
            }
        } catch (IOException e) {
            log.warn("[ImageSeeder] 더미 원본 정리 실패 — {} ({})", dir, e.getMessage());
        }
        return n;
    }

    private MediaDecryptor encryptor() {
        String keyPath = props.decrypt().rvsKeyPath();
        if (!StringUtils.hasText(keyPath)) {
            log.warn("[ImageSeeder] 복호화 REAL 인데 키 경로가 없어 평문으로 둡니다 — voice.decrypt.rvs-key-path");
            return null;
        }
        try {
            return MediaDecryptor.fromKeyFile(Path.of(keyPath.trim()));
        } catch (Exception e) {
            log.warn("[ImageSeeder] 키를 읽지 못해 평문으로 둡니다 — {}", e.getMessage());
            return null;
        }
    }

    static String sha256(byte[] b) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
    }

    private static String slash(Path p) {
        return p.toAbsolutePath().normalize().toString().replace('\\', '/');
    }
}
