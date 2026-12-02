package egovframework.unstructured.collector.common.inbound;

import egovframework.unstructured.collector.common.config.VoiceDirState;
import egovframework.unstructured.collector.common.config.VoiceProperties;
import lombok.extern.log4j.Log4j2;

import java.io.IOException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/** 동기화 폴더 읽기 — 목록 기반(2-1 · 계획서 2.3.1). */
@Log4j2
public class ListingInboundLocator implements InboundLocator {

    private static final DateTimeFormatter YMD = DateTimeFormatter.BASIC_ISO_DATE;

    /** 종류별 동기화 폴더 — 런타임 경로({@link VoiceDirState})를 그때그때 읽는다(시뮬레이터가 경로를 바꿀 수 있다). */
    private final Function<InboundKind, Path> roots;
    /** 종류별 ESB 후처리 정리 폴더 — null 을 돌려주면 정리 폴더를 보지 않는다. */
    private final Function<InboundKind, Path> sortedRoots;
    private final VoiceProperties props;
    /** KST 시계 — 날짜 폴더 · 끝 표식 판정. 시험이 바꿔 끼운다. */
    private final Clock clock;

    public ListingInboundLocator(Function<InboundKind, Path> roots, VoiceProperties props, Clock clock) {
        this(roots, kind -> null, props, clock);
    }

    public ListingInboundLocator(Function<InboundKind, Path> roots, Function<InboundKind, Path> sortedRoots,
                                 VoiceProperties props, Clock clock) {
        this.roots = roots;
        this.sortedRoots = sortedRoots == null ? kind -> null : sortedRoots;
        this.props = props;
        this.clock = clock;
    }

    /** 운영 연결 — 접견 = {@code receive-meet} → {@code sorted-meet} · 사진 = {@code receive-photo} → {@code sorted-photo}. */
    public static ListingInboundLocator of(VoiceDirState dirs, VoiceProperties props, Clock clock) {
        return new ListingInboundLocator(
                kind -> Path.of(kind == InboundKind.MEET ? dirs.receiveMeet() : dirs.receivePhoto()),
                kind -> Path.of(kind == InboundKind.MEET ? dirs.sortedMeet() : dirs.sortedPhoto()), props, clock);
    }

    @Override
    public Path root(InboundKind kind) {
        return roots.apply(kind);
    }

    /** 정리 폴더 — 수신 폴더와 같으면 null(같은 폴더를 두 번 읽지 않고 옮기지도 않는다). */
    @Override
    public Path sortedRoot(InboundKind kind) {
        Path s = sortedRoots.apply(kind);
        Path r = root(kind);
        return s == null || (r != null && same(s, r)) ? null : s;
    }

    /** 같은 폴더인가 — 절대 경로로 맞춰 본다. */
    static boolean same(Path a, Path b) {
        return a.toAbsolutePath().normalize().equals(b.toAbsolutePath().normalize());
    }

    @Override
    public InboundIndex snapshot(InboundKind kind) {
        VoiceProperties.Inbound in = props.inbound();
        Path root = root(kind);
        List<PathMatcher> ignore = matchers(in.ignorePatterns(), kind);
        String marker = in.reconcile().doneMarker() == null ? "" : in.reconcile().doneMarker().trim();
        LocalDate today = LocalDate.now(clock);
        Instant todayStart = today.atStartOfDay(clock.getZone()).toInstant();
        Set<String> wanted = in.dateSubdir() ? recentDates(today, in.lookbackDays()) : Set.of();

        Collector c = new Collector(ignore, marker, todayStart);
        List<Path> read = new ArrayList<>();
        List<Path> dateDirs = new ArrayList<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(root)) {
            for (Path p : ds) {
                BasicFileAttributes a = attrs(p);
                if (a == null) {
                    continue;
                }
                if (a.isDirectory()) {
                    if (wanted.contains(p.getFileName().toString())) {
                        dateDirs.add(p);
                    }
                } else if (a.isRegularFile()) {
                    c.add(p, a);
                }
            }
            read.add(root);
        } catch (NoSuchFileException | NotDirectoryException e) {
            throw new InboundUnreadableException(root, "폴더가 없다", e);
        } catch (IOException | DirectoryIteratorException | SecurityException e) {
            throw new InboundUnreadableException(root, e.getClass().getSimpleName() + ": " + e.getMessage(), e);
        }
        dateDirs.sort(Comparator.comparing((Path p) -> p.getFileName().toString()).reversed());
        for (Path d : dateDirs) {
            try (DirectoryStream<Path> ds = Files.newDirectoryStream(d)) {
                for (Path p : ds) {
                    BasicFileAttributes a = attrs(p);
                    if (a != null && a.isRegularFile()) {
                        c.add(p, a);
                    }
                }
                read.add(d);
            } catch (IOException | DirectoryIteratorException | SecurityException e) {
                log.warn("[Inbound:{}] 날짜 폴더를 읽지 못했다 — {} ({}) · 그 안의 건은 미도착으로 남고 다음 회차에 다시 본다",
                        kind, slash(d), e.toString());
            }
        }
        readSorted(kind, in, today, c, read);
        return new InboundIndex(kind, root, read, c.files, c.ignored, c.done, clock.instant());
    }

    /** 정리 폴더(후처리로 옮긴 파일 · 재처리 몫) — 루트 + 청소 전 날짜 폴더(보관 일수 + 오늘). 없거나 못 읽으면 건너뛴다(수신 폴더가 먼저다). */
    private void readSorted(InboundKind kind, VoiceProperties.Inbound in, LocalDate today, Collector c, List<Path> read) {
        Path s = sortedRoot(kind);
        if (s == null) {
            return;
        }
        Set<String> wanted = in.dateSubdir() ? recentDates(today, Math.max(in.lookbackDays(), in.retentionDays() + 1)) : Set.of();
        List<Path> dateDirs = new ArrayList<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(s)) {
            for (Path p : ds) {
                BasicFileAttributes a = attrs(p);
                if (a == null) {
                    continue;
                }
                if (a.isDirectory()) {
                    if (wanted.contains(p.getFileName().toString())) {
                        dateDirs.add(p);
                    }
                } else if (a.isRegularFile()) {
                    c.add(p, a, true);
                }
            }
            read.add(s);
        } catch (NoSuchFileException | NotDirectoryException e) {
            return;   // 정리 폴더가 아직 없다 — 옮긴 적이 없다
        } catch (IOException | DirectoryIteratorException | SecurityException e) {
            log.warn("[Inbound:{}] 정리 폴더를 읽지 못했다 — {} ({}) · 수신 폴더만 본다", kind, slash(s), e.toString());
            return;
        }
        dateDirs.sort(Comparator.comparing((Path p) -> p.getFileName().toString()).reversed());
        for (Path d : dateDirs) {
            try (DirectoryStream<Path> ds = Files.newDirectoryStream(d)) {
                for (Path p : ds) {
                    BasicFileAttributes a = attrs(p);
                    if (a != null && a.isRegularFile()) {
                        c.add(p, a, true);
                    }
                }
                read.add(d);
            } catch (IOException | DirectoryIteratorException | SecurityException e) {
                log.warn("[Inbound:{}] 정리 날짜 폴더를 읽지 못했다 — {} ({})", kind, slash(d), e.toString());
            }
        }
    }

    /** 최근 N일 날짜 폴더 이름 — 오늘부터 거슬러 N개(오늘 · 어제 · 그제 …). */
    static Set<String> recentDates(LocalDate today, int lookbackDays) {
        Set<String> out = new LinkedHashSet<>();
        for (int i = 0; i < Math.max(1, lookbackDays); i++) {
            out.add(today.minusDays(i).format(YMD));
        }
        return out;
    }

    /** 제외 규칙 — 잘못된 패턴은 경고만 남기고 뺀다(배치를 멈추지 않는다). */
    static List<PathMatcher> matchers(List<String> patterns, InboundKind kind) {
        List<PathMatcher> out = new ArrayList<>();
        if (patterns == null) {
            return out;
        }
        for (String raw : patterns) {
            String p = raw == null ? "" : raw.trim();
            if (p.isEmpty()) {
                continue;
            }
            try {
                out.add(FileSystems.getDefault().getPathMatcher("glob:" + p));
            } catch (RuntimeException e) {
                log.warn("[Inbound:{}] 제외 규칙을 읽지 못해 뺀다 — '{}' ({})", kind, p, e.getMessage());
            }
        }
        return out;
    }

    /** 목록에 나온 이름의 속성 — 그 사이 사라졌으면 null(다음 회차에 다시 본다). */
    private static BasicFileAttributes attrs(Path p) {
        try {
            return Files.readAttributes(p, BasicFileAttributes.class);
        } catch (IOException | SecurityException e) {
            return null;
        }
    }

    private static String slash(Path p) {
        return p.toString().replace('\\', '/');
    }

    /** 읽은 파일을 대조 대상 · 제외 · 끝 표식으로 가른다. */
    private static final class Collector {
        final List<PathMatcher> ignore;
        final String marker;
        final Instant todayStart;
        final List<InboundIndex.Entry> files = new ArrayList<>();
        final List<InboundIndex.Entry> ignored = new ArrayList<>();
        boolean done;

        Collector(List<PathMatcher> ignore, String marker, Instant todayStart) {
            this.ignore = ignore;
            this.marker = marker;
            this.todayStart = todayStart;
        }

        void add(Path p, BasicFileAttributes a) {
            add(p, a, false);
        }

        void add(Path p, BasicFileAttributes a, boolean sorted) {
            InboundIndex.Entry e = new InboundIndex.Entry(p, a.size(), a.lastModifiedTime().toInstant(), sorted);
            Path name = p.getFileName();
            if (!marker.isEmpty() && name.toString().equalsIgnoreCase(marker)) {
                // 끝 표식은 대조 대상이 아니다 — 수신 폴더에 오늘 쓰였으면 '끝' · 오래된 것은 보관 기간 청소가 치운다
                done |= !sorted && !e.modified().isBefore(todayStart);
                ignored.add(e);
                return;
            }
            for (PathMatcher m : ignore) {
                if (m.matches(name)) {
                    ignored.add(e);
                    return;
                }
            }
            files.add(e);
        }
    }
}
