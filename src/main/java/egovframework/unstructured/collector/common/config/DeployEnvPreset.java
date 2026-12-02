package egovframework.unstructured.collector.common.config;

import lombok.extern.log4j.Log4j2;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** 배포 환경 자동 감지 — OS 와 active profile 로 ROOT_DIR · 브로커 URL · 로그 컬렉터 URL 기본값을 정한다. */
@Log4j2
@Component
public class DeployEnvPreset {

    public enum Kind {
        LOCAL,  // 로컬 실행
        K8S     // 쿠버네티스 배포
    }

    public static final String ROOT_WINDOWS = "C:/k8s/unstructured_collector";
    public static final String ROOT_LINUX = "/k8s/unstructured_collector";
    /** 운영(prod) 데이터 볼륨 마운트 위치 — 차트 deployment.volume.dataMountPath 와 같아야 한다. */
    public static final String PROD_MOUNT = "/kcais";
    public static final String ROOT_PROD = PROD_MOUNT + "/unstructured_collector";
    public static final String BROKER_LOCAL = "http://localhost:8082";
    public static final String BROKER_K8S = "http://borami-xvarm-broker-1joiuorqhl:8080";
    public static final String LOGC_LOCAL = "http://localhost:8090/logc";
    /** 차트(data_HelmChart/pipeline/log-collector-a2z96kgyrm)의 Service 명·포트 — 컨테이너 8080, context-path /logc. */
    public static final String LOGC_K8S = "http://log-collector-a2z96kgyrm:8080/logc";

    private final String os;
    private final boolean windows;
    private final List<String> profiles;
    private final Kind kind;
    private final String rootDir;
    private final String brokerBaseUrl;
    private final String logCollectorBaseUrl;
    private final boolean rootDirPreset;
    private final boolean brokerPreset;
    private final boolean logCollectorPreset;

    public DeployEnvPreset(Environment env, VoiceProperties props,
                           @Value("${log-collector.base-url:}") String configuredLogc) {
        this.os = System.getProperty("os.name", "");
        this.windows = os.toLowerCase(Locale.ROOT).contains("win");
        this.profiles = Arrays.asList(env.getActiveProfiles().length > 0 ? env.getActiveProfiles() : env.getDefaultProfiles());
        this.kind = (windows || profiles.contains("local")) ? Kind.LOCAL : Kind.K8S;

        String cfgRoot = norm(props.dirs().baseDir());
        this.rootDirPreset = !StringUtils.hasText(cfgRoot);
        this.rootDir = rootDirPreset ? defaultRoot(windows, profiles) : cfgRoot;
        if (needsMountCheck(windows, rootDir)) {
            requireMounted(Path.of(PROD_MOUNT));
        }

        String cfgBroker = norm(props.broker().baseUrl());
        this.brokerPreset = !StringUtils.hasText(cfgBroker);
        this.brokerBaseUrl = brokerPreset ? (kind == Kind.LOCAL ? BROKER_LOCAL : BROKER_K8S) : cfgBroker;

        String cfgLogc = norm(configuredLogc);
        this.logCollectorPreset = !StringUtils.hasText(cfgLogc);
        this.logCollectorBaseUrl = logCollectorPreset ? (kind == Kind.LOCAL ? LOGC_LOCAL : LOGC_K8S) : cfgLogc;

        log.info("[Env] {} · os={} · profiles={} → ROOT_DIR={}{} · 브로커={}{} · 로그컬렉터={}{}",
                kind, os, profiles, rootDir, rootDirPreset ? "(자동)" : "(설정)",
                brokerBaseUrl, brokerPreset ? "(자동)" : "(설정)", logCollectorBaseUrl, logCollectorPreset ? "(자동)" : "(설정)");
    }

    public String os() { return os; }
    public boolean isWindows() { return windows; }
    public List<String> profiles() { return profiles; }
    public Kind kind() { return kind; }
    /** ROOT_DIR — Windows {@code C:/k8s/…} · 운영(prod) {@code /kcais/…} · 그 밖 Linux {@code /k8s/…} (설정이 있으면 그 값 · 개발계 차트는 VOICE_BASE_DIR=/kcais/…). */
    public String rootDir() { return rootDir; }

    /** 시뮬레이션 · 시험 데이터를 쓰는 환경인가 — 개발 · 로컬 프로필만(운영 저장소에 시뮬레이션 폴더를 만들지 않는다). */
    public boolean simulationAllowed() {
        return profiles.contains("dev") || profiles.contains("local");
    }

    /** 설정이 없을 때 ROOT_DIR — Windows 는 로컬 · prod 프로파일은 /kcais · 그 밖(CI 등)은 /k8s. */
    static String defaultRoot(boolean windows, List<String> profiles) {
        if (windows) {
            return ROOT_WINDOWS;
        }
        return profiles.contains("prod") ? ROOT_PROD : ROOT_LINUX;
    }

    /** ROOT_DIR 가 /kcais 아래면(자동 · 설정 모두) 볼륨이 붙었는지 본다 — Windows 는 보지 않는다. */
    static boolean needsMountCheck(boolean windows, String rootDir) {
        return !windows && rootDir != null && (rootDir.equals(PROD_MOUNT) || rootDir.startsWith(PROD_MOUNT + "/"));
    }

    /** 데이터 볼륨이 안 붙었으면 기동을 멈춘다 — 그대로 두면 파일이 컨테이너 임시 영역에 쌓였다가 재기동 때 사라진다. */
    static void requireMounted(Path mount) {
        if (!Files.isDirectory(mount)) {
            throw new IllegalStateException("데이터 볼륨이 " + mount + " 에 마운트되지 않았습니다 — 차트 deployment.volume.dataMountPath 를 "
                    + mount + " 로 두거나 VOICE_BASE_DIR 로 저장 경로를 지정하십시오.");
        }
    }
    public String brokerBaseUrl() { return brokerBaseUrl; }
    public String logCollectorBaseUrl() { return logCollectorBaseUrl; }

    /** 화면·API 용 요약. */
    public Map<String, Object> snapshot() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("kind", kind.name());
        m.put("kindLabel", kind == Kind.LOCAL ? "로컬 (Windows / local 프로파일)" : "배포 (Linux / K8s)");
        m.put("os", os);
        m.put("windows", windows);
        m.put("profiles", profiles);
        m.put("rootDir", rootDir);
        m.put("rootDirSource", rootDirPreset ? "자동(OS)" : "설정(voice.dirs.base-dir)");
        m.put("brokerBaseUrl", brokerBaseUrl);
        m.put("brokerBaseUrlSource", brokerPreset ? "자동(환경)" : "설정(voice.broker.base-url)");
        m.put("logCollectorBaseUrl", logCollectorBaseUrl);
        m.put("logCollectorBaseUrlSource", logCollectorPreset ? "자동(환경)" : "설정(log-collector.base-url)");
        return m;
    }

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
}
