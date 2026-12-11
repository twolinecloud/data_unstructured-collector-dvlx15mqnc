package egovframework.unstructured.collector.common.config;

import egovframework.unstructured.collector.common.model.VoiceKind;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/** 디렉터리 5종의 런타임 상태 — ROOT_DIR 아래 표준 배치. */
@Log4j2
@Component
@RequiredArgsConstructor
public class VoiceDirState {

    /** 시뮬레이션 원본(개발 · 로컬 전용) — 시뮬레이션 데이터 생성이 DB 파일명과 1:1 인 더미 파일을 놓는 곳(VOICE_SIM_ORIGINAL_DIR). */
    public static final String REL_SIM_ORIGINAL = "sim/original_voice_files";
    public static final String REL_RECEIVE_MEET = "esb/meet";
    public static final String REL_RECEIVE_PHONE = "esb/phone";
    /** 복호화(라이브러리) 작업 폴더 — 평문 음성 · 멱등 표식(.processed) · 사진 미도착 장부(inbound). */
    public static final String REL_WORK = "decoding";
    /** 사진 동기화 폴더(회의 D5) — 아래 5종과 달리 화면 경로 표 · 바꾸기 대상에는 아직 넣지 않았다. */
    public static final String REL_RECEIVE_PHOTO = "esb/photo";
    /** WF9 스풀 — 복호화 폴더 옆(Wf9Spool · VOICE_RISK_WF9_SPOOL_DIR 이 비었을 때). */
    public static final String REL_WF9_SPOOL = "wf9-spool";
    /** ESB 후처리 정리 폴더 — 대조로 도착이 확인된 접견 · 사진을 (YYYYMMDD/) 아래로 옮겨 둔다(2026-12-02). */
    public static final String REL_SORTED_MEET = "meet";
    public static final String REL_SORTED_PHOTO = "photo";
    /** 옛 배치의 부모 폴더(2026-12-02 전 {ROOT}/xvram/…) — 기동 때 새 자리로 옮긴다. */
    static final String LEGACY_PARENT = "xvram";

    /** 화면 표기 순서·라벨 — 시뮬레이터 상단 서브헤더와 같다. */
    public static final List<String[]> LABELS = List.of(
            new String[] {"simOriginal", "시뮬레이션 원본", "더미 음성 파일이 놓이는 곳 (개발 · 로컬 시뮬레이션 데이터 생성 · 운영은 만들지 않음)"},
            new String[] {"receiveMeet", "ESB 수신 (접견)", "보라미 동기화(ESB)가 접견 녹음을 넣는 곳"},
            new String[] {"receivePhone", "ESB 수신 (전화)", "ESB 전화 프로바이더가 떨구는 곳"},
            new String[] {"work", "복호화", "복호화 산출물 · 멱등 표식 · 사진 미도착 장부"});

    private final VoiceProperties props;
    private final DeployEnvPreset env;

    /** WF9 스풀 설정값 — 비었을 때만 옛 스풀을 옮긴다(설정으로 준 자리는 건드리지 않는다). */
    @Value("${voice.risk-wf9.spool-dir:}")
    private String wf9SpoolDir;

    private volatile String baseDir;
    private volatile String simOriginal;
    private volatile String receiveMeet;
    private volatile String receivePhone;
    private volatile String work;

    @PostConstruct
    void init() {
        Map<String, String> c = configured();
        this.baseDir = c.get("baseDir");
        this.simOriginal = c.get("simOriginal");
        this.receiveMeet = c.get("receiveMeet");
        this.receivePhone = c.get("receivePhone");
        this.work = c.get("work");
        migrateLegacyLayout();
        log.info("[Dirs] ROOT_DIR={} · 시뮬레이션 원본={}{} · 수신(접견={} 전화={}) · 복호화={} · 결과는 PV 에 남기지 않음(에이전트 커넥터 전송)",
                baseDir, simOriginal, env.simulationAllowed() ? "" : "(운영 · 만들지 않음)", receiveMeet, receivePhone, work);
        ensureDirs();
    }

    /** 옛 배치({ROOT}/xvram/…)를 새 자리로 옮긴다 — 설정으로 경로를 준 폴더는 건드리지 않는다. */
    private void migrateLegacyLayout() {
        Path legacy = Path.of(baseDir, LEGACY_PARENT);
        if (!Files.isDirectory(legacy, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        VoiceProperties.Dirs d = props.dirs();
        if (norm(d.work()).isEmpty()) {
            moveLegacy(legacy.resolve("decoding"), Path.of(work));
            if (norm(wf9SpoolDir).isEmpty()) {
                moveLegacy(legacy.resolve(REL_WF9_SPOOL), Path.of(work).resolveSibling(REL_WF9_SPOOL));
            }
        }
        if (norm(d.simOriginal()).isEmpty()) {
            moveLegacy(legacy.resolve("original_voice_files"), Path.of(simOriginal));
        }
        try (Stream<Path> left = Files.list(legacy)) {
            long n = left.count();
            if (n == 0) {
                Files.delete(legacy);
                log.info("[Dirs] 옛 폴더를 지웠다 — {} (비었음)", legacy);
            } else {
                log.warn("[Dirs] 옛 폴더에 항목 {}개가 남았다 — {} (새 자리에 같은 이름이 있거나 모르는 폴더 · 확인 뒤 지울 것)", n, legacy);
            }
        } catch (IOException e) {
            log.warn("[Dirs] 옛 폴더를 정리하지 못했다 — {} ({})", legacy, e.toString());
        }
    }

    /** 옛 폴더 하나를 새 자리로 옮긴다(빈 폴더는 지우기 · 새 자리가 없으면 이름 바꾸기 · 있으면 파일 단위로, 같은 이름은 새 자리 것) — 실패해도 기동은 이어 가고 다음 기동 때 다시 한다. */
    static void moveLegacy(Path from, Path to) {
        if (!Files.isDirectory(from, LinkOption.NOFOLLOW_LINKS) || from.toAbsolutePath().normalize().equals(to.toAbsolutePath().normalize())) {
            return;
        }
        try {
            boolean empty;
            try (Stream<Path> s = Files.list(from)) {
                empty = s.findAny().isEmpty();
            }
            if (empty) {
                Files.delete(from);
                return;
            }
            if (Files.notExists(to, LinkOption.NOFOLLOW_LINKS)) {
                Files.createDirectories(to.getParent());
                Files.move(from, to, StandardCopyOption.ATOMIC_MOVE);
                log.info("[Dirs] 옛 경로를 옮겼다 — {} → {}", from, to);
                return;
            }
            List<Path> files;
            try (Stream<Path> s = Files.walk(from)) {
                files = s.filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)).toList();
            }
            int moved = 0;
            int kept = 0;
            for (Path f : files) {
                Path dest = to.resolve(from.relativize(f).toString());
                if (Files.exists(dest, LinkOption.NOFOLLOW_LINKS)) {
                    kept++;
                    continue;
                }
                Files.createDirectories(dest.getParent());
                Files.move(f, dest);
                moved++;
            }
            try (Stream<Path> s = Files.walk(from)) {
                for (Path p : s.sorted(Comparator.reverseOrder()).toList()) {
                    if (Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) {
                        try (Stream<Path> in = Files.list(p)) {
                            if (in.findAny().isEmpty()) {
                                Files.delete(p);
                            }
                        }
                    }
                }
            }
            if (kept == 0) {
                log.info("[Dirs] 옛 경로를 합쳤다 — {} → {} (파일 {}개)", from, to, moved);
            } else {
                log.warn("[Dirs] 옛 경로를 합쳤다 — {} → {} (파일 {}개 · 새 자리에 같은 이름이 있어 남긴 {}개)", from, to, moved, kept);
            }
        } catch (IOException | RuntimeException e) {
            log.warn("[Dirs] 옛 경로를 옮기지 못했다 — {} → {} ({}) · 다음 기동 때 다시 한다", from, to, e.toString());
        }
    }

    public String baseDir() { return baseDir; }
    public String simOriginal() { return simOriginal; }
    public String receiveMeet() { return receiveMeet; }
    public String receivePhone() { return receivePhone; }
    public String work() { return work; }

    /** 사진 동기화 폴더 — 보라미가 사진을 넣는 곳. */
    public String receivePhoto() {
        return or(props.dirs().receivePhoto(), norm(baseDir) + "/" + REL_RECEIVE_PHOTO);
    }

    /** ESB 후처리 정리 폴더(접견) — 비우면 {ROOT}/meet. */
    public String sortedMeet() {
        return or(props.dirs().sortedMeet(), norm(baseDir) + "/" + REL_SORTED_MEET);
    }

    /** ESB 후처리 정리 폴더(사진) — 비우면 {ROOT}/photo. */
    public String sortedPhoto() {
        return or(props.dirs().sortedPhoto(), norm(baseDir) + "/" + REL_SORTED_PHOTO);
    }

    /** 종류별 수신 디렉터리. */
    public Path receiveDir(VoiceKind kind) {
        return Path.of(kind == VoiceKind.MEET ? receiveMeet : receivePhone);
    }

    /** 시뮬레이션 원본 폴더 — 접견·전화 더미 파일이 같은 폴더에 놓인다(이름으로 구분 · 개발 · 로컬 전용). */
    public Path simOriginalDir(VoiceKind kind) {
        return Path.of(simOriginal);
    }

    /** 표준 폴더를 만든다(CREATE_IF_NOT_EXISTS) — 앱 기동 · 경로 변경 · 시뮬레이션 데이터 생성/초기화 때. ROOT_DIR 밖 ESB 수신 폴더는 만들지 않는다(없으면 missing · 경고). */
    public Map<String, String> ensureDirs() {
        Map<String, String> out = new LinkedHashMap<>();
        List<String[]> labels = new ArrayList<>(LABELS);
        labels.add(new String[] {"receivePhoto", "동기화 폴더 (사진)", "보라미가 사진을 넣는 곳"});
        if (props.inbound().sort()) {
            labels.add(new String[] {"sortedMeet", "후처리 정리 (접견)", "대조로 도착이 확인된 접견 파일을 날짜 폴더로 옮겨 두는 곳"});
            labels.add(new String[] {"sortedPhoto", "후처리 정리 (사진)", "대조로 도착이 확인된 사진을 날짜 폴더로 옮겨 두는 곳"});
        }
        for (String[] l : labels) {
            if ("simOriginal".equals(l[0]) && !env.simulationAllowed()) {
                out.put(l[0], "skipped");   // 시뮬레이션 원본 — 운영 저장소에는 만들지 않는다
                continue;
            }
            String d = switch (l[0]) {
                case "receivePhoto" -> receivePhoto();
                case "sortedMeet" -> sortedMeet();
                case "sortedPhoto" -> sortedPhoto();
                default -> snapshot().get(l[0]);
            };
            try {
                Path p = Path.of(d);
                boolean existed = Files.isDirectory(p);
                if (l[0].startsWith("receive") && !isUnderBase(d)) {
                    // ESB 수신 폴더(ROOT_DIR 밖 · 12-11 {RE|IR|IM}_3D_CC)는 상대가 만든다 — root 로 만들면 ESB 가 못 쓸 수 있다
                    out.put(l[0], existed ? "exists" : "missing");
                    if (!existed) {
                        log.warn("[Dirs] ESB 수신 폴더 없음 — {} ({}) · ROOT_DIR 밖이라 만들지 않는다", d, l[1]);
                    }
                    continue;
                }
                Files.createDirectories(p);
                out.put(l[0], existed ? "exists" : "created");
                if (!existed) {
                    log.info("[Dirs] 디렉터리 생성 — {} ({})", d, l[1]);
                }
            } catch (Exception e) {
                out.put(l[0], "error: " + e.getMessage());
                log.warn("[Dirs] 디렉터리 생성 실패 — {} ({})", d, e.getMessage());
            }
        }
        return out;
    }

    /** ROOT_DIR(우리 저장소) 아래인가 — 밖이면 남의 폴더라 만들지 않는다. */
    private boolean isUnderBase(String dir) {
        String b = norm(baseDir);
        String v = norm(dir);
        return !b.isEmpty() && (v.equals(b) || v.startsWith(b.endsWith("/") ? b : b + "/"));
    }

    /** 현재 경로 전체(조회·화면 표시용). */
    public Map<String, String> snapshot() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("baseDir", baseDir);
        m.put("simOriginal", simOriginal);
        m.put("receiveMeet", receiveMeet);
        m.put("receivePhone", receivePhone);
        m.put("work", work);
        return m;
    }

    /** 기동 시 값(되돌리기 기준) — 설정이 비면 ROOT_DIR(OS 자동) 아래 표준 배치. */
    public Map<String, String> configured() {
        VoiceProperties.Dirs d = props.dirs();
        Map<String, String> std = layoutOf(env.rootDir());
        Map<String, String> m = new LinkedHashMap<>();
        m.put("baseDir", std.get("baseDir"));
        m.put("simOriginal", or(d.simOriginal(), std.get("simOriginal")));
        m.put("receiveMeet", or(d.receiveMeet(), std.get("receiveMeet")));
        m.put("receivePhone", or(d.receivePhone(), std.get("receivePhone")));
        m.put("work", or(d.work(), std.get("work")));
        return m;
    }

    private static String or(String configured, String fallback) {
        String v = norm(configured);
        return v.isEmpty() ? fallback : v;
    }

    /** ROOT_DIR 하나로 표준 배치를 만든다 — 프리셋과 [ROOT_DIR 로 채우기] 가 쓴다. */
    public static Map<String, String> layoutOf(String root) {
        String b = norm(root);
        Map<String, String> m = new LinkedHashMap<>();
        m.put("baseDir", b);
        m.put("simOriginal", b + "/" + REL_SIM_ORIGINAL);
        m.put("receiveMeet", b + "/" + REL_RECEIVE_MEET);
        m.put("receivePhone", b + "/" + REL_RECEIVE_PHONE);
        m.put("work", b + "/" + REL_WORK);
        return m;
    }

    /** 시뮬레이터 프리셋 — 이 환경 기본 · Windows 로컬 · Linux/K8s PV 표준 배치. */
    public List<Map<String, Object>> presets() {
        List<Map<String, Object>> out = new ArrayList<>();
        out.add(preset("이 환경 기본 (" + (env.isWindows() ? "Windows" : "Linux") + ")", "configured", configured()));
        out.add(preset("Windows 로컬 " + DeployEnvPreset.ROOT_WINDOWS, "win", layoutOf(DeployEnvPreset.ROOT_WINDOWS)));
        out.add(preset("Linux / K8s PV(개발계 · 운영) " + DeployEnvPreset.ROOT_PROD, "pv", layoutOf(DeployEnvPreset.ROOT_PROD)));
        return out;
    }

    private static Map<String, Object> preset(String label, String key, Map<String, String> dirs) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key", key);
        m.put("label", label);
        m.put("dirs", dirs);
        return m;
    }

    /** 경로를 바꾼다. 주어진 키만 바꾸고 나머지는 그대로 둔다. */
    public Map<String, String> set(Map<String, String> values) {
        Map<String, String> before = snapshot();
        if (values == null || values.isEmpty()) {
            return before;
        }
        Map<String, String> next = new LinkedHashMap<>(before);
        for (Map.Entry<String, String> e : values.entrySet()) {
            String key = e.getKey() == null ? "" : e.getKey().trim();
            String val = norm(e.getValue());
            if (!before.containsKey(key)) {
                throw new IllegalArgumentException("알 수 없는 디렉터리 키: " + key
                        + " (baseDir/simOriginal/receiveMeet/receivePhone/work)");
            }
            if (val.isEmpty()) {
                throw new IllegalArgumentException(key + " 경로가 비어 있다");
            }
            next.put(key, val);
        }
        this.baseDir = next.get("baseDir");
        this.simOriginal = next.get("simOriginal");
        this.receiveMeet = next.get("receiveMeet");
        this.receivePhone = next.get("receivePhone");
        this.work = next.get("work");
        log.info("[Dirs] 경로 변경 — {} → {}", before, snapshot());
        ensureDirs();
        return before;
    }

    /** 기동 시 값으로 되돌린다. */
    public void resetToConfigured() {
        init();
    }

    /** 표기를 통일한다 — 역슬래시를 슬래시로. Windows 도 슬래시를 받아들이고, 화면·로그에서 비교하기 쉽다. */
    private static String norm(String s) {
        if (s == null) {
            return "";
        }
        String v = s.trim().replace('\\', '/');
        while (v.length() > 1 && v.endsWith("/")) {
            v = v.substring(0, v.length() - 1);
        }
        return v;
    }

    /** 절대경로 표기(화면 대조용). 상대경로는 프로세스 작업 디렉터리 기준. */
    public static String toAbs(String p) {
        try {
            return Path.of(p).toAbsolutePath().normalize().toString().replace('\\', '/');
        } catch (Exception e) {
            return p;
        }
    }
}
