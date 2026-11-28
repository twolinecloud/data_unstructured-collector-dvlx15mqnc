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

/**
 * 동기화 폴더 정리(2-5 · 계획서 2.3.3 '지우는 때') — 배치 끝에 한 번 부른다. 확보 단계는 읽기만 하고, 지우는 일은 여기서만 한다.
 *
 * <ol>
 *   <li><b>끝난 건</b> — 호출자가 고른 건(그 DOC_ID 를 쓰는 건이 이 배치에서 모두 성공 · 변경 없음 · 이미 처리됨)의 파일을 폴더 목록에서
 *       이름으로 찾아 <b>그 이름의 파일을 모두</b>(다른 날짜 폴더 사본 포함) 지운다. 실패 · 중단 건은 호출자가 넘기지 않는다 — 남아야
 *       재처리가 다시 읽는다</li>
 *   <li><b>보관 기간 청소</b>({@code retention-days} · R3) — 대상 밖 · 실패로 남은 파일 · 쓰다 만 임시 이름 · 지난 끝 표식을 치운다.
 *       날짜 폴더 안의 파일은 <b>폴더 날짜와 수정 시각이 둘 다</b> 보관 기간을 넘겨야 지운다 — 보라미가 수정 시각을 원본대로 두거나
 *       날짜 폴더가 업무 날짜여도(Q-a) 막 넣은 파일을 지우지 않게 한다. 루트의 파일은 수정 시각으로만 본다. 비게 된 지난 날짜 폴더도
 *       지운다. 날짜 이름이 아닌 하위 폴더 · 링크는 건드리지 않는다</li>
 * </ol>
 *
 * <p>{@code delete-after=NEVER}(시험 · 실데이터)면 아무것도 지우지 않는다. 삭제 실패는 경고만 남긴다 — 성공한 건을 실패로 뒤집지 않고,
 * 다음 배치 정리가 다시 한다. 로그에는 개수만 남긴다(파일 이름은 지우지 못한 파일의 경고에만).</p>
 *
 * <p>이름은 모두 폴더 목록에서 얻는다 — {@code Files.exists} 로 묻지 않는다({@link InboundLocator}).</p>
 */
@Log4j2
public class InboundCleaner {

    private static final Pattern DATE_DIR = Pattern.compile("[0-9]{8}");

    private final InboundLocator locator;
    private final VoiceProperties props;
    /** KST 시계 — 보관 기간 · 날짜 폴더 판정. 시험이 바꿔 끼운다. */
    private final Clock clock;

    public InboundCleaner(InboundLocator locator, VoiceProperties props, Clock clock) {
        this.locator = locator;
        this.props = props;
        this.clock = clock;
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
    public record Report(int deleted, int deleteFailed, int purged, int purgeFailed, int purgedDirs, String note) {

        /** 정리할 것이 없다 — 브로커 방식(받은 사본은 건마다 지운다). */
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

    /**
     * 보관 기간 청소 — 루트의 오래된 파일 · 지난 날짜 폴더의 오래된 파일 · 비게 된 지난 날짜 폴더.
     *
     * @return 못 한 사유(폴더를 못 읽음). 했으면 null
     */
    private String purge(InboundKind kind, Counter c) {
        int days = props.inbound().retentionDays();
        if (days <= 0) {
            return null;
        }
        Path root = locator.root(kind);
        Instant cutoff = clock.instant().minus(Duration.ofDays(days));
        LocalDate cutoffDate = LocalDate.now(clock).minusDays(days);
        List<Path> oldDateDirs = new ArrayList<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(root)) {
            for (Path p : ds) {
                BasicFileAttributes a = attrs(p);
                if (a == null || a.isSymbolicLink()) {
                    continue;
                }
                if (a.isRegularFile()) {
                    if (a.lastModifiedTime().toInstant().isBefore(cutoff)) {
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
            String why = "보관 기간 청소 못 함 — 폴더를 읽지 못했다(" + e.getClass().getSimpleName() + ")";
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

    private enum Result { DELETED, GONE, FAILED }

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
