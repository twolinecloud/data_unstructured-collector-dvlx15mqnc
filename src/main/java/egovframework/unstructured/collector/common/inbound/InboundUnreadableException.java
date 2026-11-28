package egovframework.unstructured.collector.common.inbound;

import java.nio.file.Path;

/**
 * 동기화 폴더를 읽을 수 없다 — 폴더가 없거나(마운트 끊김) 권한이 없다. <b>빈 폴더와 다르다</b>: 기다려도 오지 않으므로
 * 대조기는 기다리지 않고 받을 건 전부를 이 사유로 실패시킨다(계획서 2.3.4).
 */
public class InboundUnreadableException extends IllegalStateException {

    private final transient Path root;

    public InboundUnreadableException(Path root, String why, Throwable cause) {
        super("동기화 폴더를 읽을 수 없다 — " + slash(root) + " (" + why + ")", cause);
        this.root = root;
    }

    public Path root() {
        return root;
    }

    private static String slash(Path p) {
        return p == null ? "(경로 없음)" : p.toString().replace('\\', '/');
    }
}
