package egovframework.unstructured.collector.common.inbound;

import egovframework.unstructured.collector.common.model.VoiceFile;
import egovframework.unstructured.collector.common.model.VoiceTarget;

import java.nio.file.Path;
import java.util.Collection;
import java.util.function.BooleanSupplier;

/**
 * <b>원천 파일 확보</b> — 접견 녹음 · 수용자 사진 한 건을 우리 스토리지에서 읽을 수 있게 만든다. 그 뒤(복호화 · STT · 저장 ·
 * 매핑)는 이 인터페이스를 모른다.
 *
 * <p><b>왜 자리를 따로 만들었나</b>(2026-11-28 · XVARM 제거 구현 계획서): 건마다 XVARM 브로커에 추출을 요청하고 수신 폴더를
 * 기다리던 방식({@code BrokerAcquirer} · {@code voice.acquire.mode=BROKER})이 2026-11-26 회의(D2 · D3)로 보라미 배치가 전용 폴더에
 * 미리 넣어 주는 방식({@code SyncedFolderAcquirer} · SYNCED)으로 바뀐다. 두 방식이 같은 자리에 끼워지도록 접견
 * {@code VoiceCollectService} 와 사진 {@code ImageCollectService} 가 이 인터페이스만 부른다.</p>
 *
 * <p><b>배치 앞 대조</b>(2단계): 동기화 방식은 받을 건 전부를 배치 앞에서 폴더와 한 번에 맞추고({@link #prepare}), 건마다는 그
 * 결과({@link Reconciled})로 파일을 집는다. 브로커 방식은 건마다 요청하므로 대조하지 않는다({@link Reconciled#notUsed()}).</p>
 *
 * <p>실패 · 중단은 {@link IllegalStateException} 으로 알린다 — 사유 문구는 호출자가 그대로 T4 에 남긴다(교정번호 · 업무 값은 넣지 않는다).
 * 전화는 이 인터페이스를 쓰지 않는다(XVARM 과 무관한 ESB 전화 연계 · 범위 밖).</p>
 */
public interface SourceFileAcquirer {

    /** 확보 방식 — 기동 로그 · 배치 로그에 보인다. 예: {@code BROKER(MOCK)} · {@code SYNCED(DOC_ID)} */
    String mode();

    /**
     * 사진 건에 FILEKEY 가 있어야 받을 수 있나 — 브로커는 FILEKEY(XVARM 저장 위치)로 원본을 찾는다.
     * 동기화 방식은 DOC_ID 로 찾으므로 필요 없다.
     */
    boolean requiresFileKey();

    /** 배치 앞에서 동기화 폴더를 대조하는 방식인가 — 동기화 = true · 브로커(건마다 요청) = false. */
    boolean reconcilesBatch();

    /**
     * 받은 파일이 우리 것인가 — 건이 끝나면 호출자가 지워도 되나.
     * <ul>
     *   <li>브로커: 우리 요청으로 브로커가 만든 사본 → 지운다(true · 지금 동작)</li>
     *   <li>동기화: 보라미가 넣어 준 <b>원본</b> → 건마다 지우지 않는다(false). 실패 · 중단 건은 남아야 재처리가 다시 읽는다.
     *       성공한 건만 배치 끝 정리가 지운다({@code voice.inbound.delete-after})</li>
     * </ul>
     */
    boolean ownsReceivedFile();

    /** 대기 예산을 지금부터 연다 — 대조기와 같은 시계로. 사진은 배치 하나가 이것을 청크마다 같이 쓴다. */
    WaitBudget openBudget(WaitPolicy policy);

    /**
     * 배치 앞 대조 — 받을 건 전부를 폴더와 한 번에 맞춘다. 미도착이 있으면 예산 안에서 다시 본다.
     *
     * @param waitKeys 예산 안에서 기다릴 건
     * @param onceKeys 한 번만 보고 없으면 바로 실패시킬 건(사진 (나) 무리)
     * @param listener 회차마다 진행(화면 '대조 중 · 도착 M/N'). null 이면 알리지 않는다
     * @return 브로커 방식은 {@link Reconciled#notUsed()}
     */
    Reconciled prepare(InboundKind kind, Collection<InboundKey> waitKeys, Collection<InboundKey> onceKeys,
                       WaitBudget budget, BooleanSupplier canceled, ArrivalReconciler.RoundListener listener);

    /**
     * 접견 녹음 한 건 — 쓰기가 끝난(크기 안정) 파일.
     *
     * @param execId     이번 배치 실행 ID — 브로커 요청 키에 넣는다(재처리 배치가 새로 추출받게)
     * @param reconciled 배치 앞 대조 결과 — 동기화 방식이 쓴다. 그 목록에 없던 건이면 그 자리에서 한 번 본다
     * @param canceled   중단 여부 — 기다리는 동안에도 보고, 참이면 곧바로 멈춘다
     */
    VoiceFile acquireMeet(VoiceTarget target, String execId, Reconciled reconciled, BooleanSupplier canceled);

    /**
     * 수용자 사진 한 건 — 받은 파일의 경로. 지워도 되는지는 {@link #ownsReceivedFile()} 가 정한다.
     *
     * @param reconciled 배치 앞(청크) 대조 결과 — 동기화 방식이 쓴다
     * @param trace      단계별 실행 기록(6번 탭 표본 한 건)에 남길 곳. {@code null} 이면 남기지 않는다
     */
    Path acquirePhoto(PhotoRequest req, Reconciled reconciled, BooleanSupplier canceled, TraceSink trace);

    /**
     * 사진 매핑 표 {@code filekey} 자리(NOT NULL)에 남길 값 — 그 사진을 어디서 받았는지 되짚는 키.
     * 브로커 방식은 XVARM FILEKEY 그대로다. 동기화 방식은 받은 파일의 상대 경로를 넣는다
     * (계획서 2.3.3 1안 · DDL 없이 — XVARM 조인을 빼면 FILEKEY 가 없다).
     *
     * @param received {@link #acquirePhoto} 가 돌려준 파일
     */
    String photoRecordKey(PhotoRequest req, Path received);

    /** 사진 실행 결과의 '받은 곳' 표시 — SIM 검증({@code sim})이면 수집기 안의 흉내로 받는다. */
    String photoSourceLabel(boolean sim);

    /**
     * 배치 끝 정리(2-5 · 계획서 2.3.3) — 끝난 건의 동기화 파일을 지우고 오래 남은 파일을 보관 기간대로 청소한다.
     * 브로커 방식은 받은 사본을 건마다 지우므로 할 일이 없다. 삭제 실패는 경고만 — 성공한 건을 실패로 뒤집지 않는다.
     *
     * @param done 지워도 되는 건 — 그 DOC_ID 를 쓰는 건이 이 배치에서 모두 끝났을 때만 호출자가 넣는다. 비면 보관 기간 청소만
     */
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
    record PhotoRequest(String docId, String fileKey, String requestId, String receiveName, boolean sim,
                        InboundKey inbound) {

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
