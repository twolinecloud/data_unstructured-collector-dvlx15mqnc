package egovframework.unstructured.collector.common.inbound;

import egovframework.unstructured.collector.common.model.VoiceFile;
import egovframework.unstructured.collector.common.model.VoiceTarget;

import java.nio.file.Path;
import java.util.Collection;
import java.util.function.BooleanSupplier;

/** 원천 파일 확보 — 접견 녹음 · 수용자 사진 한 건을 우리 스토리지에서 읽을 수 있게 만든다. */
public interface SourceFileAcquirer {

    /** 확보 방식 — 기동 로그 · 배치 로그에 보인다. 예: {@code BROKER(MOCK)} · {@code SYNCED(DOC_ID)} */
    String mode();

    /** 사진 건에 FILEKEY 가 있어야 받을 수 있나 — 브로커는 FILEKEY(XVARM 저장 위치)로 원본을 찾는다. */
    boolean requiresFileKey();

    /** 배치 앞에서 동기화 폴더를 대조하는 방식인가 — 동기화 = true · 브로커(건마다 요청) = false. */
    boolean reconcilesBatch();

    /** 받은 파일이 우리 것인가 — 건이 끝나면 호출자가 지워도 되나. */
    boolean ownsReceivedFile();

    /** 대기 예산을 지금부터 연다 — 대조기와 같은 시계로. 사진은 배치 하나가 이것을 청크마다 같이 쓴다. */
    WaitBudget openBudget(WaitPolicy policy);

    /** 배치 앞 대조 — 받을 건 전부를 폴더와 한 번에 맞춘다. */
    Reconciled prepare(InboundKind kind, Collection<InboundKey> waitKeys, Collection<InboundKey> onceKeys,
                       WaitBudget budget, BooleanSupplier canceled, ArrivalReconciler.RoundListener listener);

    /** 접견 녹음 한 건 — 쓰기가 끝난(크기 안정) 파일. */
    VoiceFile acquireMeet(VoiceTarget target, String execId, Reconciled reconciled, BooleanSupplier canceled);

    /** 수용자 사진 한 건 — 받은 파일의 경로. */
    Path acquirePhoto(PhotoRequest req, Reconciled reconciled, BooleanSupplier canceled, TraceSink trace);

    /** 사진 매핑 표 {@code filekey} 자리(NOT NULL)에 남길 값 — 그 사진을 어디서 받았는지 되짚는 키. */
    String photoRecordKey(PhotoRequest req, Path received);

    /** 사진 실행 결과의 '받은 곳' 표시 — SIM 검증({@code sim})이면 수집기 안의 흉내로 받는다. */
    String photoSourceLabel(boolean sim);

    /** 배치 끝 정리(2-5 · 계획서 2.3.3) — 끝난 건의 동기화 파일을 지우고 오래 남은 파일을 보관 기간대로 청소한다. */
    default InboundCleaner.Report cleanUp(InboundKind kind, Collection<InboundKey> done) {
        return InboundCleaner.Report.none();
    }

    /**
     * 사진 한 건 요청.
     *
     * @param docId       공통파일 DOC_ID
     * @param fileKey     XVARM FILEKEY — 브로커 방식만 쓴다(조인을 빼면 비어 있다)
     * @param requestId   멱등 키 — 같은 값이면 브로커가 다시 추출하지 않는다(배치마다 다르게 만든다)
     * @param receiveName 받을 이름(브로커) — 접견 음성과 섞이지 않게 접두를 둔다
     * @param sim         SIM 검증(6번 탭) 실행 — 원본이 수집기 저장소에만 있어 수집기 안의 흉내로 받는다
     * @param inbound     동기화 폴더에서 찾을 키 — DOC_ID · 공통파일 FILE_NM · 교정번호#순번
     */
    record PhotoRequest(
            String docId,        // 공통파일 DOC_ID
            String fileKey,      // XVARM FILEKEY — 브로커 방식만 쓴다(조인을 빼면 비어 있다)
            String requestId,    // 멱등 키 — 같은 값이면 브로커가 다시 추출하지 않는다(배치마다 다르게 만든다)
            String receiveName,  // 받을 이름(브로커) — 접견 음성과 섞이지 않게 접두를 둔다
            boolean sim,         // SIM 검증(6번 탭) 실행 — 원본이 수집기 저장소에만 있어 수집기 안의 흉내로 받는다
            InboundKey inbound   // 동기화 폴더에서 찾을 키 — DOC_ID · 공통파일 FILE_NM · 교정번호#순번
    ) {

        /** 브로커 방식만 쓰는 요청 — 동기화 폴더 키는 DOC_ID 로만 만든다(원본 파일명 없음). */
        public PhotoRequest(String docId, String fileKey, String requestId, String receiveName, boolean sim) {
            this(docId, fileKey, requestId, receiveName, sim, InboundKey.photo(docId, null, requestId));
        }
    }

    /** 실행 기록 한 줄 — 제목 · 종류(HTTP · SHELL · CODE · SQL) · 명령 · 결과. */
    @FunctionalInterface
    interface TraceSink {
        void add(String title, String kind, String command, String result);
    }
}
