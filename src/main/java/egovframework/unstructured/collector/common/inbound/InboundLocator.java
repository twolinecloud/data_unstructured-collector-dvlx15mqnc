package egovframework.unstructured.collector.common.inbound;

import java.nio.file.Path;

/** 동기화 폴더 읽기 — 폴더 목록(READDIR)으로만 본다. */
public interface InboundLocator {

    /** 그 종류의 동기화 폴더(루트). */
    Path root(InboundKind kind);

    /** 폴더를 한 번 읽는다 — 루트 + 최근 N일 날짜 하위 폴더({@code YYYYMMDD} · KST) + 정리 폴더(있으면). */
    InboundIndex snapshot(InboundKind kind);

    /** 그 종류의 ESB 후처리 정리 폴더 — 없으면 null(후처리를 하지 않는 구성 · 시험). */
    default Path sortedRoot(InboundKind kind) {
        return null;
    }
}
