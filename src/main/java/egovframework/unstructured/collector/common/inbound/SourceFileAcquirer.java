package egovframework.unstructured.collector.common.inbound;

import egovframework.unstructured.collector.common.model.VoiceFile;
import egovframework.unstructured.collector.common.model.VoiceTarget;

import java.nio.file.Path;
import java.util.Collection;
import java.util.function.BooleanSupplier;

/** 원천 파일 확보 — 보라미가 동기화 폴더에 넣어 준 접견 녹음 · 수용자 사진 한 건을 배치 앞 대조 결과로 집는다. */
public interface SourceFileAcquirer {

    /** 확보 방식 — 기동 로그 · 배치 로그에 보인다. 예: {@code SYNCED(DOC_ID)} */
    String mode();

    /** 대기 예산을 지금부터 연다 — 대조기와 같은 시계로. 사진은 배치 하나가 이것을 청크마다 같이 쓴다. */
    WaitBudget openBudget(WaitPolicy policy);

    /** 배치 앞 대조 — 받을 건 전부를 폴더와 한 번에 맞춘다. */
    Reconciled prepare(InboundKind kind, Collection<InboundKey> waitKeys, Collection<InboundKey> onceKeys,
                       WaitBudget budget, BooleanSupplier canceled, ArrivalReconciler.RoundListener listener);

    /** 접견 녹음 한 건 — 쓰기가 끝난(크기 안정) 파일. */
    VoiceFile acquireMeet(VoiceTarget target, String execId, Reconciled reconciled, BooleanSupplier canceled);

    /** 수용자 사진 한 건 — 받은 파일의 경로. {@code key} 는 DOC_ID · 공통파일 FILE_NM · 교정번호#순번. */
    Path acquirePhoto(InboundKey key, Reconciled reconciled, BooleanSupplier canceled, TraceSink trace);

    /** 사진 매핑 표 {@code filekey} 열(NOT NULL)에 남길 값 — 받은 동기화 파일의 상대 경로(열 이름은 옛 XVARM 파일키 자리 그대로다). */
    String photoSourcePath(Path received);

    /** 사진 실행 결과의 '받은 곳' 표시 — SIM 검증({@code sim})이면 끝에 표시를 붙인다. */
    String photoSourceLabel(boolean sim);

    /** 배치 끝 정리(2-5 · 계획서 2.3.3) — 끝난 건의 동기화 파일을 지우고 오래 남은 파일을 보관 기간대로 청소한다. */
    default InboundCleaner.Report cleanUp(InboundKind kind, Collection<InboundKey> done) {
        return InboundCleaner.Report.none();
    }

    /** 실행 기록 한 줄 — 제목 · 종류(HTTP · SHELL · CODE · SQL) · 명령 · 결과. */
    @FunctionalInterface
    interface TraceSink {
        void add(String title, String kind, String command, String result);
    }
}
