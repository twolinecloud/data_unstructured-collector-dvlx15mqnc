package egovframework.unstructured.collector.common.inbound;

import egovframework.unstructured.collector.common.config.VoiceProperties;
import egovframework.unstructured.collector.common.config.VoiceProperties.DeleteAfter;
import lombok.extern.log4j.Log4j2;

import java.io.IOException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** 동기화 폴더 정리(2-5 · 계획서 2.3.3 '지우는 때') — 배치 끝에 한 번 부른다. */
@Log4j2
public class InboundCleaner {

    private static final Pattern DATE_DIR = Pattern.compile("[0-9]{8}");

    private final InboundLocator locator;
    private final VoiceProperties props;
    /** KST 시계 — 보관 기간 · 날짜 폴더 판정. 시험이 바꿔 끼운다. */
    private final Clock clock;
    /** 루트 파일의 나이 기준 — 운영은 도착 시각(ARRIVED) · 시험은 수정 시각(MODIFIED). */
    private final AgeClock age;

    /** 루트 파일 나이 — 보관 기간 청소가 이 시각으로 본다. */
    @FunctionalInterface
    public interface AgeClock {
        /** 수정 시각만 — 시험이 수정 시각을 바꿔 오래된 파일을 만든다(Linux 는 그때 ctime 이 지금이 된다). */
        AgeClock MODIFIED = (p, a) -> a.lastModifiedTime().toInstant();
        /** 도착 시각 — 수정 시각과 ctime(쓰거나 옮긴 때) 중 늦은 것 · 원본 수정 시각을 둔 채 넣어도 일찍 지우지 않는다. ctime 이 없으면(Windows) 수정 시각. */
        AgeClock ARRIVED = (p, a) -> {
            Instant m = a.lastModifiedTime().toInstant();
            try {
                Object ct = Files.getAttribute(p, "unix:ctime", LinkOption.NOFOLLOW_LINKS);
                return ct instanceof FileTime t && t.toInstant().isAfter(m) ? t.toInstant() : m;
            } catch (IOException | UnsupportedOperationException | IllegalArgumentException | SecurityException e) {
                return m;
            }
        };

        Instant of(Path p, BasicFileAttributes a);
    }

    public InboundCleaner(InboundLocator locator, VoiceProperties props, Clock clock) {
        this(locator, props, clock, AgeClock.ARRIVED);
    }

    public InboundCleaner(InboundLocator locator, VoiceProperties props, Clock clock, AgeClock age) {
        this.locator = locator;
        this.props = props;
        this.clock = clock;
        this.age = age;
    }

    /**
     * 정리 결과.
     *
     * @param deleted      끝난 건의 파일을 지운 수(다른 날짜 폴더 사본 포함)
     * @param deleteFailed 끝난 건의 파일을 지우지 못한 수
     * @param purged       보관 기간 청소로 지운 파일 수
     * @param purgeFailed  보관 기간 청소에서 지우지 못한 수
     * @param purgedDirs   비게 되어 지운 지난 날짜 폴더 수
     * @param note         정리를 하지 않았거나 일부를 못 한 사유 — {@code delete-after=NEVER} · 폴더를 못 읽음. 없으면 null
     */
    public record Report(
            int deleted,       // 끝난 건의 파일을 지운 수(다른 날짜 폴더 사본 포함)
            int deleteFailed,  // 끝난 건의 파일을 지우지 못한 수
            int purged,        // 보관 기간 청소로 지운 파일 수
            int purgeFailed,   // 보관 기간 청소에서 지우지 못한 수
            int purgedDirs,    // 비게 되어 지운 지난 날짜 폴더 수
            String note        // 정리를 하지 않았거나 일부를 못 한 사유 — {@code delete-after=NEVER} · 폴더를 못 읽음
    ) {

        /** 정리할 것이 없다 — 정리를 하지 않는 구현(시험 대역)의 기본값. */
        public static Report none() {
            return new Report(0, 0, 0, 0, 0, null);
        }

        /** 로그 · 실행 결과 한 줄 — 이름은 넣지 않는다. */
        public String summary() {
            String s = "끝난 건 파일 " + deleted + "개 지움" + (deleteFailed > 0 ? "(못 지움 " + deleteFailed + ")" : "")
                    + (purged > 0 || purgeFailed > 0
                        ? " · 보관 기간 청소 " + purged + "개" + (purgeFailed > 0 ? "(못 지움 " + purgeFailed + ")" : "") : "")
                    + (purgedDirs > 0 ? " · 빈 날짜 폴더 " + purgedDirs + "개" : "");
            return note == null ? s : s + " · " + note;
        }
    }

    /**
     * 배치 끝 정리.
     *
     * @param done 지워도 되는 건 — 호출자가 DOC_ID 단위로 고른다(그 DOC_ID 를 쓰는 건이 이 배치에서 모두 끝났을 때만).
     *             비어 있으면 보관 기간 청소만 한다
     */
    public Report cleanUp(InboundKind kind, Collection<InboundKey> done) {
        VoiceProperties.Inbound in = props.inbound();
        if (in.deleteAfter() == DeleteAfter.NEVER) {
            Report r = new Report(0, 0, 0, 0, 0, "지우지 않음 — delete-after=NEVER");
            log.info("[Inbound:{}] 배치 끝 정리 — {}", kind, r.note());
            return r;
        }
        Counter c = new Counter();
        String note = null;
        if (done != null && !done.isEmpty()) {
            try {
                InboundIndex index = locator.snapshot(kind);
                Set<Path> seen = new HashSet<>();
                for (InboundKey k : done) {
                    for (InboundIndex.Entry e : index.named(k, in.naming())) {
                        if (seen.add(e.path())) {
                            switch (delete(kind, e.path(), "끝난 건")) {
                                case DELETED -> c.deleted++;
                                case FAILED -> c.deleteFailed++;
                                case GONE -> { }
                            }
                        }
                    }
                }
            } catch (InboundUnreadableException e) {
                note = "끝난 건을 지우지 못함 — " + e.getMessage();
                log.warn("[Inbound:{}] {} · 남은 파일은 다음 배치 정리 · 보관 기간 청소가 치운다", kind, note);
            }
        }
        String purgeNote = purge(kind, c);
        if (purgeNote != null) {
            note = note == null ? purgeNote : note + " · " + purgeNote;
        }
        Report r = new Report(c.deleted, c.deleteFailed, c.purged, c.purgeFailed, c.purgedDirs, note);
        log.info("[Inbound:{}] 배치 끝 정리 — {}", kind, r.summary());
        return r;
    }

    /** 보관 기간 청소 — 수신 폴더와 정리 폴더 각각. */
    private String purge(InboundKind kind, Counter c) {
        int days = props.inbound().retentionDays();
        if (days <= 0) {
            return null;
        }
        Instant cutoff = clock.instant().minus(Duration.ofDays(days));
        LocalDate cutoffDate = LocalDate.now(clock).minusDays(days);
        String note = purge(kind, locator.root(kind), false, cutoff, cutoffDate, c);
        Path sorted = locator.sortedRoot(kind);
        String sortedNote = sorted == null ? null : purge(kind, sorted, true, cutoff, cutoffDate, c);
        return note == null ? sortedNote : sortedNote == null ? note : note + " · " + sortedNote;
    }

    /** 한 폴더 — 루트의 오래된 파일(도착 시각) · 지난 날짜 폴더의 오래된 파일 · 비게 된 지난 날짜 폴더. 정리 폴더가 없으면 조용히 넘어간다. */
    private String purge(InboundKind kind, Path root, boolean sorted, Instant cutoff, LocalDate cutoffDate, Counter c) {
        List<Path> oldDateDirs = new ArrayList<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(root)) {
            for (Path p : ds) {
                BasicFileAttributes a = attrs(p);
                if (a == null || a.isSymbolicLink()) {
                    continue;
                }
                if (a.isRegularFile()) {
                    if (age.of(p, a).isBefore(cutoff)) {
                        count(c, delete(kind, p, "보관 기간"));
                    }
                } else if (a.isDirectory()) {
                    LocalDate d = dateOf(p.getFileName().toString());
                    if (d != null && d.isBefore(cutoffDate)) {
                        oldDateDirs.add(p);
                    }
                }
            }
        } catch (IOException | DirectoryIteratorException | SecurityException e) {
            if (sorted && e instanceof NoSuchFileException) {
                return null;   // 정리 폴더가 아직 없다 — 옮긴 적이 없다
            }
            String why = (sorted ? "정리 폴더 " : "") + "보관 기간 청소 못 함 — 폴더를 읽지 못했다(" + e.getClass().getSimpleName() + ")";
            log.warn("[Inbound:{}] {} · {}", kind, why, slash(root));
            return why;
        }
        for (Path d : oldDateDirs) {
            boolean left = false;
            try (DirectoryStream<Path> ds = Files.newDirectoryStream(d)) {
                for (Path p : ds) {
                    BasicFileAttributes a = attrs(p);
                    if (a != null && a.isRegularFile() && a.lastModifiedTime().toInstant().isBefore(cutoff)) {
                        Result r = delete(kind, p, "보관 기간");
                        count(c, r);
                        left |= r == Result.FAILED;
                    } else {
                        left = true;   // 아직 기간 안의 파일 · 하위 폴더 · 링크 — 폴더째 지우지 않는다
                    }
                }
            } catch (IOException | DirectoryIteratorException | SecurityException e) {
                log.warn("[Inbound:{}] 지난 날짜 폴더를 읽지 못해 건너뛴다 — {} ({})", kind, slash(d), e.toString());
                continue;
            }
            if (!left) {
                try {
                    Files.delete(d);
                    c.purgedDirs++;
                } catch (DirectoryNotEmptyException | NoSuchFileException e) {
                    // 그새 보라미가 넣었거나 이미 지워졌다 — 다음 청소가 본다
                } catch (IOException | SecurityException e) {
                    log.warn("[Inbound:{}] 빈 날짜 폴더를 지우지 못했다 — {} ({})", kind, slash(d), e.toString());
                }
            }
        }
        return null;
    }

    private enum Result {
        DELETED,  // 지웠다
        GONE,     // 그새 없어졌다
        FAILED    // 지우지 못했다(경고만)
    }

    /** 지운다 — 그새 없어졌으면 GONE. 실패는 경고만. */
    private static Result delete(InboundKind kind, Path p, String why) {
        try {
            Files.delete(p);
            return Result.DELETED;
        } catch (NoSuchFileException e) {
            return Result.GONE;
        } catch (IOException | SecurityException e) {
            log.warn("[Inbound:{}] 동기화 파일을 지우지 못했다({}) — {} ({}) · 다음 정리가 다시 한다", kind, why, p.getFileName(), e.toString());
            return Result.FAILED;
        }
    }

    private static void count(Counter c, Result r) {
        switch (r) {
            case DELETED -> c.purged++;
            case FAILED -> c.purgeFailed++;
            case GONE -> { }
        }
    }

    /** 링크를 따라가지 않는 속성 — 그새 사라졌으면 null. */
    private static BasicFileAttributes attrs(Path p) {
        try {
            return Files.readAttributes(p, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (IOException | SecurityException e) {
            return null;
        }
    }

    /** {@code YYYYMMDD} 폴더 이름의 날짜 — 아니면 null. */
    static LocalDate dateOf(String name) {
        if (name == null || !DATE_DIR.matcher(name).matches()) {
            return null;
        }
        try {
            return LocalDate.parse(name, DateTimeFormatter.BASIC_ISO_DATE);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private static String slash(Path p) {
        return p == null ? "(없음)" : p.toString().replace('\\', '/');
    }

    private static final class Counter {
        int deleted;
        int deleteFailed;
        int purged;
        int purgeFailed;
        int purgedDirs;
    }
}
