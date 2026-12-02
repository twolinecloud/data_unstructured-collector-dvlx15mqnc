package egovframework.unstructured.collector.common.inbound;

import egovframework.unstructured.collector.common.config.VoiceProperties;
import egovframework.unstructured.collector.common.config.VoiceProperties.DeleteAfter;
import egovframework.unstructured.collector.common.config.VoiceProperties.InboundNaming;
import lombok.extern.log4j.Log4j2;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** ESB 후처리(2026-12-02 결정 ④) — 대조로 도착이 확인된 파일을 정리 폴더({ROOT}/meet · photo/(YYYYMMDD/))로 옮긴다. */
@Log4j2
public class InboundSorter {

    /** 다른 볼륨으로 옮길 때 쓰는 임시 이름 머리 — 점으로 시작해 제외 규칙(.*)에 걸린다. */
    static final String TEMP_PREFIX = ".sorting-";

    private final InboundLocator locator;
    private final VoiceProperties props;
    /** KST 시계 — 수신 폴더 루트에 온 파일의 날짜 폴더(오늘). */
    private final Clock clock;

    public InboundSorter(InboundLocator locator, VoiceProperties props, Clock clock) {
        this.locator = locator;
        this.props = props;
        this.clock = clock;
    }

    /** 후처리를 하는 설정인가 — sort=true 이고 지우기가 NEVER(시험 · 실데이터 · 손대지 않음)가 아닐 때. */
    public static boolean enabled(VoiceProperties.Inbound in) {
        return in.sort() && in.deleteAfter() != DeleteAfter.NEVER;
    }

    /** 옮기지 않는 사유 — 옮기면 null. 기동 로그가 쓴다. */
    public String disabledReason(InboundKind kind) {
        VoiceProperties.Inbound in = props.inbound();
        if (!in.sort()) {
            return "후처리 안 함(sort=false)";
        }
        if (in.deleteAfter() == DeleteAfter.NEVER) {
            return "후처리 안 함(delete-after=NEVER)";
        }
        return locator.sortedRoot(kind) == null ? "후처리 안 함(정리 폴더가 없거나 수신 폴더와 같음)" : null;
    }

    /** 도착한 파일을 옮기고 옮긴 경로로 바꾼 결과를 돌려준다 — 못 옮긴 건은 수신 폴더 경로 그대로(던지지 않는다). */
    public Reconciled sort(Reconciled r) {
        if (r == null || !r.used() || r.kind() == null || r.arrived().isEmpty() || r.unreadable() != null
                || !enabled(props.inbound())) {
            return r;
        }
        Path sortedRoot = locator.sortedRoot(r.kind());
        if (sortedRoot == null) {
            return r;
        }
        try {
            return sortInto(r, sortedRoot);
        } catch (RuntimeException e) {
            log.warn("[Inbound:{}] 후처리가 깨져 수신 폴더에서 그대로 읽는다 — {}", r.kind(), e.toString());
            return r;
        }
    }

    private Reconciled sortInto(Reconciled r, Path sortedRoot) {
        InboundKind kind = r.kind();
        Path rcvRoot = locator.root(kind);
        Path sortedAbs = sortedRoot.toAbsolutePath().normalize();
        Counter c = new Counter();
        Map<Path, Path> movedTo = new HashMap<>();   // 같은 파일을 쓰는 건이 여럿이면 한 번만 옮긴다(못 옮기면 null)
        Map<InboundKey, Reconciled.Arrival> out = new LinkedHashMap<>();
        for (Map.Entry<InboundKey, Reconciled.Arrival> e : r.arrived().entrySet()) {
            Reconciled.Arrival a = e.getValue();
            Path src = a.path();
            if (src.toAbsolutePath().normalize().startsWith(sortedAbs)) {
                c.already++;
                out.put(e.getKey(), a);
                continue;
            }
            if (!movedTo.containsKey(src)) {
                movedTo.put(src, move(kind, a, target(src, rcvRoot, sortedRoot), r.index(), c));
            }
            Path dst = movedTo.get(src);
            out.put(e.getKey(), dst == null ? a : new Reconciled.Arrival(dst, a.size(), a.ext(),
                    a.copies().stream().filter(p -> !p.equals(dst)).toList()));
        }
        log.info("[Inbound:{}] 후처리 — 정리 폴더로 옮김 {} · 이미 정리됨 {} · 그대로 {}(크기 바뀜 {} · 못 옮김 {}) · {}",
                kind, c.moved, c.already, c.changed + c.failed, c.changed, c.failed, slash(sortedRoot));
        return new Reconciled(r.used(), kind, out, r.failed(), r.ambiguous(), r.unstable(), r.extras(), r.rounds(),
                r.waited(), r.canceled(), r.doneMarker(), r.index(), r.unreadable());
    }

    /** 옮길 자리 — 수신 날짜 폴더 이름 그대로 · 루트에 온 파일은 오늘(KST) · 날짜 폴더를 안 쓰면 정리 폴더 루트. 이름은 바꾸지 않는다. */
    Path target(Path src, Path rcvRoot, Path sortedRoot) {
        String name = src.getFileName().toString();
        if (!props.inbound().dateSubdir()) {
            return sortedRoot.resolve(name);
        }
        Path parent = src.getParent();
        String dir = parent == null || parent.getFileName() == null ? "" : parent.getFileName().toString();
        boolean dated = InboundCleaner.dateOf(dir) != null && (rcvRoot == null || !ListingInboundLocator.same(parent, rcvRoot));
        String date = dated ? dir : LocalDate.now(clock).format(DateTimeFormatter.BASIC_ISO_DATE);
        return sortedRoot.resolve(date).resolve(name);
    }

    /** 한 파일을 옮긴다 — 옮긴 경로 · 못 옮기면 null(수신 폴더에서 읽는다). */
    private Path move(InboundKind kind, Reconciled.Arrival a, Path dst, InboundIndex index, Counter c) {
        Path src = a.path();
        String clash = clash(index, src, dst);
        if (clash != null) {
            c.failed++;
            log.warn("[Inbound:{}] 정리 폴더에 이름 규칙상 같은 다른 파일이 있어 옮기지 않는다 — {} ↔ {} · 수신 폴더에서 읽는다",
                    kind, src.getFileName(), clash);
            return null;
        }
        long now = sizeOf(src);
        if (now != a.size()) {
            if (now < 0) {
                c.failed++;    // 사라졌다 — 확보가 '대조 뒤 사라졌다' 로 실패시킨다
            } else {
                c.changed++;   // 쓰는 중 — 확보가 '쓰기가 끝나지 않았다' 로 실패시킨다
            }
            return null;
        }
        try {
            Files.createDirectories(dst.getParent());
            try {
                Files.move(src, dst, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                copyThenSwap(kind, src, dst, a.size());
            }
            c.moved++;
            return dst;
        } catch (IOException | RuntimeException e) {
            c.failed++;
            log.warn("[Inbound:{}] 정리 폴더로 옮기지 못해 수신 폴더에서 읽는다 — {} ({})", kind, src.getFileName(), e.toString());
            return null;
        }
    }

    /** 다른 볼륨 — 숨김 이름으로 복사 · 크기 확인 · 같은 폴더 안 원자적 이름 바꾸기 · 원본 지우기(실패는 경고만). */
    private static void copyThenSwap(InboundKind kind, Path src, Path dst, long size) throws IOException {
        Path tmp = dst.resolveSibling(TEMP_PREFIX + dst.getFileName());
        try {
            Files.copy(src, tmp, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
            if (Files.size(tmp) != size || Files.size(src) != size) {
                throw new IOException("복사 중 크기가 바뀌었다(대조 때 " + size + " bytes)");
            }
            Files.move(tmp, dst, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException e) {
            deleteQuietly(tmp);
            throw e;
        }
        try {
            Files.delete(src);
        } catch (IOException | RuntimeException e) {
            log.warn("[Inbound:{}] 복사는 했으나 수신 폴더 원본을 지우지 못했다 — {} ({}) · 보관 기간 청소가 치운다",
                    kind, src.getFileName(), e.toString());
        }
    }

    /** 옮길 폴더에 이름 규칙상 같은 다른 파일이 있나 — 있으면 그 이름(같이 두면 다음 대조가 '모호'). */
    private String clash(InboundIndex index, Path src, Path dst) {
        if (index == null) {
            return null;
        }
        InboundNaming naming = props.inbound().naming();
        Path dir = dst.getParent().toAbsolutePath().normalize();
        String mine = src.getFileName().toString();
        String key = lookupName(mine, naming);
        for (InboundIndex.Entry e : index.files()) {
            if (e.sorted() && !e.name().equals(mine) && key.equals(lookupName(e.name(), naming))
                    && e.path().getParent().toAbsolutePath().normalize().equals(dir)) {
                return e.name();
            }
        }
        return null;
    }

    /** 대조가 쓰는 이름 — ORIGINAL 은 파일명(소문자) · 그 밖은 stem. */
    private static String lookupName(String fileName, InboundNaming naming) {
        return naming == InboundNaming.ORIGINAL ? fileName.toLowerCase(Locale.ROOT) : InboundIndex.Entry.stemOf(fileName);
    }

    private static long sizeOf(Path p) {
        try {
            return Files.size(p);
        } catch (IOException | SecurityException e) {
            return -1L;
        }
    }

    private static void deleteQuietly(Path p) {
        try {
            Files.deleteIfExists(p);
        } catch (IOException | RuntimeException e) {
            log.debug("[Inbound] 임시 파일을 지우지 못했다 — {} ({})", p.getFileName(), e.toString());
        }
    }

    private static String slash(Path p) {
        return p == null ? "(없음)" : p.toString().replace('\\', '/');
    }

    private static final class Counter {
        int moved;
        int already;
        int changed;
        int failed;
    }
}
