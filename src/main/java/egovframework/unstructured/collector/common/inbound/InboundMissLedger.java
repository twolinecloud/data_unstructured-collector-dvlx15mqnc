package egovframework.unstructured.collector.common.inbound;

import lombok.extern.log4j.Log4j2;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 동기화 폴더에 <b>없던</b> 건의 장부 — 사진 (가)/(나) 두 무리를 가르고(계획서 2.2 ④), 같은 건이 며칠째 없으면 경고 한 줄로 묶는다
 * (2.3.4 끝 · 2-5).
 *
 * <ul>
 *   <li><b>처음 없는 건 (가)</b> — 배치 대기 예산 안에서 다시 본다(막 등록된 사진이 늦게 동기화되는 경우)</li>
 *   <li><b>전에도 없던 건 (나)</b> — 한 번만 보고 없으면 바로 실패. 보라미가 '전일 등록 · 변경분'만 넣는다면(Q-f) 오래전 사진은
 *       폴더에 오지 않는다 — 그런 건까지 매일 30분씩 기다리지 않게 한다</li>
 *   <li>도착하면 장부에서 지운다. 마지막으로 없던 날이 오래된 줄(대상에서 빠진 건)은 {@link #prune} 이 정리한다</li>
 * </ul>
 *
 * <p>파일 {@code {work}/inbound/photo-missing.tsv} — 한 줄 = DOC_ID · 처음 없던 날 · 마지막 없던 날 · 연속 일수(탭 구분 ·
 * 날짜는 {@code yyyyMMdd} KST). 교정번호 · 이름은 적지 않는다. 못 읽으면 빈 장부로 시작한다 — 모두 (가)가 되어 느려질 뿐 틀리지
 * 않는다. 쓰기는 임시 파일에 쓰고 옮긴다.</p>
 *
 * <p>사진 배치는 한 번에 하나만 돌고, 대조는 배치 스레드에서 한다 — 동시에 쓰지 않는다.</p>
 */
@Log4j2
public final class InboundMissLedger {

    private static final DateTimeFormatter YMD = DateTimeFormatter.BASIC_ISO_DATE;
    private static final String HEADER = "# DOC_ID\tFIRST_MISS\tLAST_MISS\tDAYS — 동기화 폴더에 없던 건(XVARM 제거 2-5 · 교정번호 없음)";

    /**
     * 장부 한 줄.
     *
     * @param first 이번 연속이 시작된 날
     * @param last  마지막으로 없던 날
     * @param days  연속으로 없던 날 수 — 하루에 여러 번 돌아도 하루로 센다. 하루라도 비면(없다고 안 본 날) 다시 1
     */
    public record Entry(String docId, LocalDate first, LocalDate last, int days) {}

    private final Path file;
    private final Clock clock;
    private final Map<String, Entry> entries = new LinkedHashMap<>();
    private boolean dirty;

    private InboundMissLedger(Path file, Clock clock) {
        this.file = file;
        this.clock = clock;
    }

    /** 읽는다 — 파일이 없으면 빈 장부. 못 읽거나 깨진 줄은 경고만 남기고 뺀다. */
    public static InboundMissLedger load(Path file, Clock clock) {
        InboundMissLedger l = new InboundMissLedger(file, clock);
        List<String> lines;
        try {
            lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        } catch (NoSuchFileException e) {
            return l;
        } catch (IOException | SecurityException e) {
            log.warn("[Inbound] 미도착 장부를 읽지 못해 빈 장부로 시작한다(모두 기다리는 무리) — {} ({})", file.getFileName(), e.toString());
            return l;
        }
        int broken = 0;
        for (String line : lines) {
            String s = line.strip();
            if (s.isEmpty() || s.startsWith("#")) {
                continue;
            }
            String[] f = s.split("\t");
            try {
                if (f.length != 4 || f[0].isBlank()) {
                    throw new IllegalArgumentException("칸 수");
                }
                Entry e = new Entry(f[0].trim(), LocalDate.parse(f[1].trim(), YMD), LocalDate.parse(f[2].trim(), YMD),
                        Math.max(1, Integer.parseInt(f[3].trim())));
                l.entries.put(e.docId(), e);
            } catch (IllegalArgumentException | DateTimeParseException e) {
                broken++;
            }
        }
        if (broken > 0) {
            log.warn("[Inbound] 미도착 장부의 깨진 줄 {}개를 뺐다 — {}", broken, file.getFileName());
            l.dirty = true;
        }
        return l;
    }

    public Path file() {
        return file;
    }

    public int size() {
        return entries.size();
    }

    /** 전에도 없던 건인가 — (나) 무리. */
    public boolean contains(String docId) {
        return docId != null && entries.containsKey(docId.trim());
    }

    public Optional<Entry> get(String docId) {
        return docId == null ? Optional.empty() : Optional.ofNullable(entries.get(docId.trim()));
    }

    /**
     * 오늘 없었다 — 어제도 없었으면 연속 일수를 하나 올리고, 오늘 이미 적었으면 그대로 둔다. 하루 넘게 비었으면 오늘부터 다시 센다.
     *
     * @return 적은 뒤의 줄 — DOC_ID 가 비었으면 null
     */
    public Entry missed(String docId) {
        if (docId == null || docId.isBlank()) {
            return null;
        }
        String id = docId.trim();
        LocalDate today = LocalDate.now(clock);
        Entry cur = entries.get(id);
        Entry next;
        if (cur == null || cur.last().isBefore(today.minusDays(1))) {
            next = new Entry(id, today, today, 1);
        } else if (cur.last().isBefore(today)) {
            next = new Entry(id, cur.first(), today, cur.days() + 1);
        } else {
            return cur;   // 오늘 이미 적었다(주기 배치 · 같은 날 재실행)
        }
        entries.put(id, next);
        dirty = true;
        return next;
    }

    /** 왔다 — 장부에서 지운다. */
    public void arrived(String docId) {
        if (docId != null && entries.remove(docId.trim()) != null) {
            dirty = true;
        }
    }

    /** 이 건들 중 연속 {@code minDays} 일 이상 없던 줄 — 경고 한 줄로 묶을 것. */
    public List<Entry> streaks(Collection<String> docIds, int minDays) {
        List<Entry> out = new ArrayList<>();
        for (String id : docIds) {
            Entry e = id == null ? null : entries.get(id.trim());
            if (e != null && e.days() >= minDays) {
                out.add(e);
            }
        }
        return out;
    }

    /**
     * 마지막으로 없던 날이 {@code keepDays} 일보다 오래된 줄을 지운다 — 대상에서 빠진 건(출소 · 다른 길로 매핑됨)이 쌓이지 않게.
     *
     * @return 지운 줄 수
     */
    public int prune(int keepDays) {
        LocalDate oldest = LocalDate.now(clock).minusDays(Math.max(1, keepDays));
        int before = entries.size();
        entries.values().removeIf(e -> e.last().isBefore(oldest));
        int n = before - entries.size();
        if (n > 0) {
            dirty = true;
        }
        return n;
    }

    /**
     * 바뀐 것이 있으면 쓴다 — 임시 파일에 쓰고 옮긴다. 못 쓰면 경고만(다음 배치는 지난 장부로 가른다).
     *
     * @return 썼거나 쓸 것이 없었으면 true
     */
    public boolean save() {
        if (!dirty) {
            return true;
        }
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        try {
            Files.createDirectories(file.getParent());
            List<String> lines = new ArrayList<>(entries.size() + 1);
            lines.add(HEADER);
            for (Entry e : entries.values()) {
                lines.add(e.docId() + "\t" + e.first().format(YMD) + "\t" + e.last().format(YMD) + "\t" + e.days());
            }
            Files.write(tmp, lines, StandardCharsets.UTF_8);
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
            dirty = false;
            return true;
        } catch (IOException | SecurityException e) {
            log.warn("[Inbound] 미도착 장부를 쓰지 못했다 — {} ({}) · 다음 배치는 지난 장부로 가른다", file.getFileName(), e.toString());
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
                // 임시 파일 — 다음 쓰기가 덮는다
            }
            return false;
        }
    }
}
