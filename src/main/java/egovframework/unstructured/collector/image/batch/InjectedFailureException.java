package egovframework.unstructured.collector.image.batch;

import egovframework.unstructured.collector.image.model.ImageStage;

/** 의도적 실패(주입) — 시험 요청(injectFailures)이 정한 건을 정한 단계에서 실패시킨다(시험 검증에서만). */
public class InjectedFailureException extends RuntimeException {

    private final transient ImageStage stage;

    public InjectedFailureException(ImageStage stage) {
        super("의도적 실패(주입) — " + stage.label() + (stage == ImageStage.MAP ? " 트랜잭션 안에서 · 커밋 전 롤백" : " 뒤"));
        this.stage = stage;
    }

    public ImageStage stage() {
        return stage;
    }
}
