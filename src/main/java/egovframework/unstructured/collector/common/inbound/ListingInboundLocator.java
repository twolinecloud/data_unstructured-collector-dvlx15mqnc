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

/**
 * 동기화 폴더 읽기 — <b>목록 기반</b>(2-1 · 계획서 2.3.1). 루트와 최근 N일({@code voice.inbound.lookback-days}) 날짜 폴더
 * ({@code YYYYMMDD} · KST)를 읽어 이름별 인덱스를 만든다.
 *
 * <ul>
 *   <li><b>루트와 날짜 폴더를 모두 본다</b> — 날짜가 '동기화한 날'인지 '업무 날짜'인지 정해지지 않았다(Q-a). 최근 N일 폴더를
 *       다 보면 어느 쪽이든 찾는다. 날짜 폴더를 안 쓰는 설정({@code date-subdir=false})이면 루트만 본다</li>
 *   <li><b>쓰는 중 · 숨김 이름은 뺀다</b>({@code ignore-patterns} · Q-c) — 보라미가 {@code .tmp} 로 쓰고 이름을 바꾸면 반쯤 쓴 파일을
 *       집지 않는다. 뺀 파일은 보관 기간 청소만 본다</li>
 *   <li><b>끝 표식</b>({@code reconcile.done-marker} · Q-g) — 그 이름의 파일이 <b>오늘(KST 00:00 이후) 쓰였으면</b> 동기화가 끝난
 *       것으로 본다. 어제 표식이 남아 있어도 오늘 기다림을 끊지 않게 하려는 것이다</li>
 *   <li><b>폴더가 없거나 못 읽으면</b> {@link InboundUnreadableException} — 빈 폴더(0개)와 구분한다. 날짜 폴더 하나를 못 읽는 것은
 *       경고만 남긴다(그 안의 건은 미도착으로 남아 다음 회차에 다시 본다)</li>
 * </ul>
 *
 * <p>{@code Files.exists} 를 쓰지 않는다 — 이름은 모두 폴더 목록에서 얻고, 속성은 목록에 나온 이름에만 읽는다({@link InboundLocator}).</p>
 */
@Log4j2
public class ListingInboundLocator implements InboundLocator {

    private static final DateTimeFormatter YMD = DateTimeFormatter.BASIC_ISO_DATE;

    /** 종류별 동기화 폴더 — 런타임 경로({@link VoiceDirState})를 그때그때 읽는다(시뮬레이터가 경로를 바꿀 수 있다). */
    private final Function<InboundKind, Path> roots;
    private final VoiceProperties props;
    /** KST 시계 — 날짜 폴더 · 끝 표식 판정. 시험이 바꿔 끼운다. */
    private final Clock clock;

    public ListingInboundLocator(Function<InboundKind, Path> roots, VoiceProperties props, Clock clock) {
        this.roots = roots;
        this.props = props;
        this.clock = clock;
    }

    /** 운영 연결 — 접견 = {@code receive-meet} · 사진 = {@code receive-photo}. */
    public static ListingInboundLocator of(VoiceDirState dirs, VoiceProperties props, Clock clock) {
        return new ListingInboundLocator(
                kind -> Path.of(kind == InboundKind.MEET ? dirs.receiveMeet() : dirs.receivePhoto()), props, clock);
    }

    @Override
    public Path root(InboundKind kind) {
        return roots.apply(kind);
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
        return new InboundIndex(kind, root, read, c.files, c.ignored, c.done, clock.instant());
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
            InboundIndex.Entry e = new InboundIndex.Entry(p, a.size(), a.lastModifiedTime().toInstant());
            Path name = p.getFileName();
            if (!marker.isEmpty() && name.toString().equalsIgnoreCase(marker)) {
                // 끝 표식은 대조 대상이 아니다 — 오늘 쓰였으면 '끝' · 오래된 것은 보관 기간 청소가 치운다
                done |= !e.modified().isBefore(todayStart);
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
