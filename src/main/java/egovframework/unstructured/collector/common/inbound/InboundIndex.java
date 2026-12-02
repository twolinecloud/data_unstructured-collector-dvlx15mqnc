package egovframework.unstructured.collector.common.inbound;

import egovframework.unstructured.collector.common.config.VoiceProperties.InboundNaming;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** 동기화 폴더를 한 번 읽은 결과 — 폴더 목록(READDIR)으로 만든 이름별 파일 표(계획서 2.3.2 '한 번 보기'). */
public final class InboundIndex {

    /** 파일 하나 — 읽은 순간의 크기 · 수정 시각 · ESB 후처리 정리 폴더에서 읽었나. */
    public record Entry(Path path, long size, Instant modified, boolean sorted) {

        /** 수신 폴더(보라미 · ESB 가 넣은 곳)의 파일. */
        public Entry(Path path, long size, Instant modified) {
            this(path, size, modified, false);
        }

        public String name() {
            return path.getFileName().toString();
        }

        /** 확장자를 뺀 이름(소문자). 점으로 시작하는 이름은 통째로 stem 이다. */
        public String stem() {
            return stemOf(name());
        }

        /** 파일명의 stem — 확장자를 뺀 이름(소문자). */
        static String stemOf(String n) {
            int dot = n.lastIndexOf('.');
            return (dot > 0 ? n.substring(0, dot) : n).toLowerCase(Locale.ROOT);
        }

        /** 확장자(소문자 · 점 없이). 없으면 빈 문자열. */
        public String ext() {
            return InboundKey.extOf(name());
        }
    }

    public enum Status {
        FOUND,      // 찾았다
        MISSING,    // 없다
        AMBIGUOUS   // 같은 폴더에 같은 이름이 둘 이상이다
    }

    /**
     * 찾은 결과.
     *
     * @param chosen    FOUND — 고른 파일
     * @param copies    FOUND — 다른 날짜 폴더에 있는 같은 이름(같은 문서를 다시 넣은 것)
     * @param conflicts AMBIGUOUS — 같은 폴더에 있는 같은 이름 전부
     */
    public record Lookup(
            Status status,
            Entry chosen,           // FOUND — 고른 파일
            List<Entry> copies,     // FOUND — 다른 날짜 폴더에 있는 같은 이름(같은 문서를 다시 넣은 것)
            List<Entry> conflicts   // AMBIGUOUS — 같은 폴더에 있는 같은 이름 전부
    ) {

        static Lookup missing() {
            return new Lookup(Status.MISSING, null, List.of(), List.of());
        }

        static Lookup found(Entry chosen, List<Entry> copies) {
            return new Lookup(Status.FOUND, chosen, List.copyOf(copies), List.of());
        }

        static Lookup ambiguous(List<Entry> conflicts) {
            return new Lookup(Status.AMBIGUOUS, null, List.of(), List.copyOf(conflicts));
        }

        /** 이 이름에 걸린 파일 전부 — 지울 때 쓴다. */
        public List<Entry> all() {
            List<Entry> out = new ArrayList<>(copies.size() + conflicts.size() + 1);
            if (chosen != null) {
                out.add(chosen);
            }
            out.addAll(copies);
            out.addAll(conflicts);
            return out;
        }
    }

    private final InboundKind kind;
    private final Path root;
    private final List<Path> dirs;
    private final List<Entry> files;
    private final List<Entry> ignored;
    private final boolean doneMarker;
    private final Instant readAt;
    private final Map<String, List<Entry>> byStem = new HashMap<>();
    private final Map<String, List<Entry>> byName = new HashMap<>();

    /**
     * @param dirs       읽은 폴더(루트 + 날짜 폴더)
     * @param files      대조 대상 파일 — 쓰는 중 · 숨김 이름(제외 규칙)과 끝 표식은 뺐다
     * @param ignored    제외 규칙에 걸린 파일 — 대조에는 쓰지 않고 보관 기간 청소만 본다
     * @param doneMarker 보라미 끝 표식이 (오늘) 있었나
     */
    public InboundIndex(InboundKind kind, Path root, List<Path> dirs, List<Entry> files, List<Entry> ignored,
                        boolean doneMarker, Instant readAt) {
        this.kind = kind;
        this.root = root;
        this.dirs = List.copyOf(dirs);
        this.files = List.copyOf(files);
        this.ignored = List.copyOf(ignored);
        this.doneMarker = doneMarker;
        this.readAt = readAt;
        for (Entry e : this.files) {
            byStem.computeIfAbsent(e.stem(), k -> new ArrayList<>()).add(e);
            byName.computeIfAbsent(e.name().toLowerCase(Locale.ROOT), k -> new ArrayList<>()).add(e);
        }
    }

    /** 빈 인덱스 — 폴더가 비어 있을 때(시험 · 브로커 방식). */
    public static InboundIndex empty(InboundKind kind, Path root, Instant readAt) {
        return new InboundIndex(kind, root, List.of(root), List.of(), List.of(), false, readAt);
    }

    /** 한 건을 찾는다. 규칙이 쓰는 이름이 비어 있으면 MISSING. */
    public Lookup find(InboundKey key, InboundNaming naming) {
        if (naming == InboundNaming.MANIFEST) {
            throw new IllegalStateException("voice.inbound.naming=MANIFEST 는 아직 쓸 수 없다 — 보라미 목록 파일 형식이 정해지지 않았다(Q-a)");
        }
        if (key == null || !key.searchable(naming)) {
            return Lookup.missing();
        }
        Map<String, List<Entry>> table = naming == InboundNaming.ORIGINAL ? byName : byStem;
        return pick(table.getOrDefault(key.lookupName(naming), List.of()));
    }

    /** 건 하나의 이름에 걸린 파일 전부 — 같은 폴더 · 다른 날짜 폴더 모두(끝난 건을 지울 때 쓴다). */
    public List<Entry> named(InboundKey key, InboundNaming naming) {
        if (key == null || naming == InboundNaming.MANIFEST || !key.searchable(naming)) {
            return List.of();
        }
        Map<String, List<Entry>> table = naming == InboundNaming.ORIGINAL ? byName : byStem;
        return List.copyOf(table.getOrDefault(key.lookupName(naming), List.of()));
    }

    static Lookup pick(List<Entry> hits) {
        if (hits.isEmpty()) {
            return Lookup.missing();
        }
        if (hits.size() == 1) {
            return Lookup.found(hits.get(0), List.of());
        }
        Map<Path, List<Entry>> perDir = new LinkedHashMap<>();
        for (Entry e : hits) {
            perDir.computeIfAbsent(e.path().getParent(), k -> new ArrayList<>()).add(e);
        }
        List<Entry> conflicts = perDir.values().stream().filter(l -> l.size() > 1).flatMap(List::stream).toList();
        if (!conflicts.isEmpty()) {
            return Lookup.ambiguous(conflicts);
        }
        // 수신 폴더(새로 온 것)를 정리 폴더(전에 옮긴 것)보다 먼저 · 그다음 최근 수정 시각
        Entry chosen = hits.stream()
                .max(Comparator.comparing((Entry e) -> !e.sorted()).thenComparing(Entry::modified)
                        .thenComparing(e -> e.path().toString()))
                .orElseThrow();
        return Lookup.found(chosen, hits.stream().filter(e -> e != chosen).toList());
    }

    /** 기대 목록 어느 건에도 걸리지 않은 수신 폴더 파일 수 — 대상 밖(보라미가 더 넣은 것). 정리 폴더(재처리 몫)는 세지 않는다. */
    public int extrasAgainst(Collection<InboundKey> keys, InboundNaming naming) {
        Set<Path> matched = new HashSet<>();
        for (InboundKey k : keys) {
            Lookup l = find(k, naming);
            l.all().forEach(e -> matched.add(e.path()));
        }
        return (int) files.stream().filter(e -> !e.sorted() && !matched.contains(e.path())).count();
    }

    public InboundKind kind() {
        return kind;
    }

    public Path root() {
        return root;
    }

    public List<Path> dirs() {
        return dirs;
    }

    public List<Entry> files() {
        return files;
    }

    public List<Entry> ignored() {
        return ignored;
    }

    /** 대조 대상 파일 수. */
    public int total() {
        return files.size();
    }

    /** 수신 폴더의 대조 대상 파일 수 — 정리 폴더는 뺀다(보라미 · ESB 가 이번에 넣은 것). */
    public int inboundTotal() {
        return (int) files.stream().filter(e -> !e.sorted()).count();
    }

    public boolean doneMarker() {
        return doneMarker;
    }

    public Instant readAt() {
        return readAt;
    }

    /** 가장 오래된 대조 대상 파일 — 상태 화면(남은 파일 나이). */
    public Optional<Entry> oldest() {
        return files.stream().min(Comparator.comparing(Entry::modified));
    }
}
