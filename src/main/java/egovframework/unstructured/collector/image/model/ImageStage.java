package egovframework.unstructured.collector.image.model;

import egovframework.unstructured.collector.common.model.StepType;

/** 수용자 이미지 파이프라인의 단계 — 리포트의 단계별 시간과 실패 지점이 이 순서다. */
public enum ImageStage {
    QUERY("최신 이미지 조회", StepType.COLLECT),     // 최신 이미지 조회 — 청크(페이지)마다 한 번
    FILEKEY("FILEKEY 추출", StepType.COLLECT),  // FILEKEY 추출 — 청크마다 한 번
    INBOUND("동기화 폴더 대조", StepType.COLLECT),   // 동기화 폴더 대조 — 청크마다 한 번, 동기화(SYNCED) 방식에서만 돈다
    ACQUIRE("파일 수신(브로커)", StepType.COLLECT),  // 파일 수신(브로커) — 건마다, 못 받은 건은 대조 사유로 실패한다
    VIRTUAL("가상 처리 지연", StepType.ANALYZE),    // 가상 처리 지연 — 건마다(시뮬레이션)
    DECRYPT("복호화", StepType.ANALYZE),         // 복호화 · 이미지 확인 — 건마다
    SAVE("저장", StepType.STORE),               // 저장 — 내부 저장소에 저장(건마다)
    MAP("DB 매핑", StepType.STORE);             // DB 매핑 — Admin DB 에 사진 매핑을 적재(건마다)

    private final String label;
    private final StepType stepType;

    ImageStage(String label, StepType stepType) {
        this.label = label;
        this.stepType = stepType;
    }

    public String label() {
        return label;
    }

    /** 이 세부 단계가 속한 비정형 3단계(C05). */
    public StepType stepType() {
        return stepType;
    }
}
