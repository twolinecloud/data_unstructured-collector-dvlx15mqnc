package egovframework.unstructured.collector.common.inbound;

import java.io.IOException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 동기화 폴더 상태 한 장(XVARM 제거 2-6 · 계획서 2.3.5 '상태 API 의 broker 칸은 inbound 로') — 상태 API · 헬스 배지가 쓴다.
 *
 * <p>담는 것: 폴더 · 읽기 가능 여부(못 읽으면 사유) · 파일 수 · 크기 합 · 날짜 폴더 수 · 최근 날짜 폴더 · 가장 오래된 파일 나이.
 * <b>파일 이름은 내보내지 않는다</b>(DOC_ID 도 — 화면 · 로그로 나가지 않게).</p>
 *
 * <p>보는 범위는 정리기({@link InboundCleaner})와 같다 — 루트의 파일과 날짜 폴더({@code YYYYMMDD}) 바로 아래 파일.
 * 그 밖의 하위 폴더 · 링크는 세지 않는다. 부를 때마다 폴더를 한 번 훑는다(상태 조회는 화면 동작 때만 — 주기 호출 없음).
 * 쓰는 중 · 숨김 이름도 센다 — 폴더에 무엇이 쌓였는지 보려는 것이다.</p>
 */
public final class InboundFolderStatus {

    private InboundFolderStatus() {
    }

    /** 설정 · 화면에서 받은 경로 문자열로 — 경로가 잘못됐으면 예외 대신 '읽을 수 없음' 으로 싣는다. */
    public static Map<String, Object> describe(String folder, Clock clock) {
        try {
            return describe(folder == null || folder.isBlank() ? null : Path.of(folder), clock);
        } catch (InvalidPathException e) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("folder", folder);
            m.put("readable", false);
            m.put("reason", "경로가 잘못됐다");
            return m;
        }
    }

    /**
     * @param root  동기화 폴더(접견 {@code receive-meet} · 사진 {@code receive-photo})
     * @param clock 파일 나이를 잴 시계
     * @return {@code folder} · {@code readable} · (못 읽으면) {@code reason} · (읽으면) {@code files} · {@code bytes} ·
     *         {@code dateDirs} · {@code latestDateDir} · {@code oldestFileAgeHours}(파일이 없으면 null)
     */
    public static Map<String, Object> describe(Path root, Clock clock) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("folder", root == null ? null : root.toString().replace('\\', '/'));
        if (root == null || !Files.isDirectory(root)) {
            m.put("readable", false);
            m.put("reason", "폴더가 없다");
            return m;
        }
        Scan s = new Scan();
        try (DirectoryStream<Path> top = Files.newDirectoryStream(root)) {
            for (Path p : top) {
                BasicFileAttributes a = attrs(p);
                if (a == null) {
                    continue;
                }
                String name = p.getFileName().toString();
                if (a.isRegularFile()) {
                    s.file(a);
                } else if (a.isDirectory() && InboundCleaner.dateOf(name) != null) {
                    s.dateDir(name);
                    try (DirectoryStream<Path> inner = Files.newDirectoryStream(p)) {
                        for (Path f : inner) {
                            BasicFileAttributes fa = attrs(f);
                            if (fa != null && fa.isRegularFile()) {
                                s.file(fa);
                            }
                        }
                    }
                }
            }
        } catch (IOException | SecurityException | DirectoryIteratorException e) {
            m.put("readable", false);
            m.put("reason", "읽지 못했다(" + e.getClass().getSimpleName() + ")");
            return m;
        }
        m.put("readable", true);
        m.put("files", s.files);
        m.put("bytes", s.bytes);
        m.put("dateDirs", s.dateDirs);
        m.put("latestDateDir", s.latest);
        m.put("oldestFileAgeHours", s.oldest == null ? null
                : Math.max(0L, Duration.between(s.oldest, clock.instant()).toHours()));
        return m;
    }

    /** 배지 · 로그 한 줄 — 예: '파일 12개 · 최근 날짜 폴더 20261128 · 가장 오래된 3일'. 못 읽으면 사유. 이름은 없다. */
    public static String line(Map<String, Object> m) {
        if (!Boolean.TRUE.equals(m.get("readable"))) {
            return "읽을 수 없음 — " + m.get("reason");
        }
        Object latest = m.get("latestDateDir");
        Object age = m.get("oldestFileAgeHours");
        return "파일 " + m.get("files") + "개"
                + (latest != null ? " · 최근 날짜 폴더 " + latest : "")
                + (age instanceof Number n ? " · 가장 오래된 " + humanAge(n.longValue()) : "");
    }

    /** 이틀 미만은 시간, 그 위는 일. */
    static String humanAge(long hours) {
        return hours >= 48 ? (hours / 24) + "일" : hours + "시간";
    }

    private static BasicFileAttributes attrs(Path p) {
        try {
            return Files.readAttributes(p, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (IOException | SecurityException e) {
            return null;   // 훑는 사이 지워졌거나 못 읽는 항목 — 세지 않는다
        }
    }

    private static final class Scan {
        int files;
        long bytes;
        int dateDirs;
        String latest;
        Instant oldest;

        void file(BasicFileAttributes a) {
            files++;
            bytes += a.size();
            Instant t = a.lastModifiedTime().toInstant();
            if (oldest == null || t.isBefore(oldest)) {
                oldest = t;
            }
        }

        void dateDir(String name) {
            dateDirs++;
            if (latest == null || name.compareTo(latest) > 0) {
                latest = name;
            }
        }
    }
}
