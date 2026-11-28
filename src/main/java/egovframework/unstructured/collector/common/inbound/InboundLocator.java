package egovframework.unstructured.collector.common.inbound;

import java.nio.file.Path;

/**
 * 동기화 폴더 읽기 — <b>폴더 목록(READDIR)으로만</b> 본다. {@code Files.exists} 는 쓰지 않는다.
 *
 * <p>수신 폴더는 NFS 이고 파일을 쓰는 쪽이 다른 서버(보라미 ESB)다. 없는 이름을 {@code exists()} 로 한 번 물으면
 * 그 '없음'이 커널의 negative dentry 에 캐시되어, 파일이 이미 디스크에 있어도 부모 폴더 속성 캐시가 만료될 때까지
 * (기본 acdirmin 30초) 계속 '없음'으로 답한다(개발계 실측 29초 지연 · {@code FileArrivalWatcher#arrived} 와 같은 이유).</p>
 */
public interface InboundLocator {

    /** 그 종류의 동기화 폴더(루트). */
    Path root(InboundKind kind);

    /**
     * 폴더를 한 번 읽는다 — 루트 + 최근 N일 날짜 하위 폴더({@code YYYYMMDD} · KST). 쓰는 중 · 숨김 이름은 뺀다.
     *
     * @throws InboundUnreadableException 루트가 없거나 읽을 수 없다(마운트 끊김 · 권한). 빈 폴더와 다르다 — 기다리지 않는다
     */
    InboundIndex snapshot(InboundKind kind);
}
