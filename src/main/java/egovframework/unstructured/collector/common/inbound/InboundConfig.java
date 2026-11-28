package egovframework.unstructured.collector.common.inbound;

import egovframework.unstructured.collector.common.broker.BrokerAcquirer;
import egovframework.unstructured.collector.common.broker.MockXvarmBrokerClient;
import egovframework.unstructured.collector.common.broker.XvarmBrokerClient;
import egovframework.unstructured.collector.common.config.VoiceDirState;
import egovframework.unstructured.collector.common.config.VoiceModeState;
import egovframework.unstructured.collector.common.config.VoiceProperties;
import egovframework.unstructured.collector.common.config.VoiceProperties.AcquireMode;
import egovframework.unstructured.collector.common.config.VoiceProperties.InboundNaming;
import egovframework.unstructured.collector.common.config.VoiceProperties.XvarmJoin;
import egovframework.unstructured.collector.common.sync.FileArrivalWatcher;
import lombok.extern.log4j.Log4j2;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;
import java.time.ZoneId;

/**
 * 파일 확보 방식({@link SourceFileAcquirer})을 <b>한 군데에서</b> 고른다 — {@code voice.acquire.mode}.
 *
 * <ul>
 *   <li>BROKER — {@link BrokerAcquirer}(건마다 XVARM 브로커 추출 요청 · 전환기 되돌리기 · 4단계에서 삭제)</li>
 *   <li>SYNCED — {@link SyncedFolderAcquirer}(보라미 동기화 폴더를 배치 앞에서 대조 · 2단계)</li>
 * </ul>
 *
 * <p>고를 수 없는 조합은 <b>기동을 막는다</b> — 조용히 다른 방식으로 돌면 '바꿨다고 믿는 설정'으로 운영이 돌게 된다.</p>
 * <ul>
 *   <li>BROKER + XVARM 조인 없음({@code voice.source.xvarm-join=NONE}) — FILEKEY 가 비어 사진은 전건 'FILEKEY 추출' 실패,
 *       접견은 빈 FILEKEY 로 브로커를 부르게 된다</li>
 *   <li>SYNCED + {@code naming=MANIFEST} — 보라미 목록 파일 형식이 정해지지 않았다(Q-a)</li>
 * </ul>
 */
@Log4j2
@Configuration
public class InboundConfig {

    /** 날짜 폴더({@code YYYYMMDD}) · 끝 표식 판정은 KST 로 한다(차트 TZ 와 무관하게). */
    public static final ZoneId KST = ZoneId.of("Asia/Seoul");

    @Bean
    public SourceFileAcquirer sourceFileAcquirer(VoiceProperties props, VoiceDirState dirs, XvarmBrokerClient broker,
                                                 MockXvarmBrokerClient mockBroker, FileArrivalWatcher watcher,
                                                 VoiceModeState modeState) {
        AcquireMode mode = props.acquire().mode();
        XvarmJoin join = props.source().xvarmJoin();
        VoiceProperties.Inbound in = props.inbound();
        check(mode, join, in.naming());
        SourceFileAcquirer acquirer = mode == AcquireMode.SYNCED
                ? synced(props, dirs, Clock.system(KST))
                : new BrokerAcquirer(broker, mockBroker, watcher, dirs, modeState);
        log.info("[Mode] 파일 확보 — acquire={} · {} · xvarm-join={} · {} | 동기화 폴더 규칙({}): {}",
                mode, acquirer.mode(), join,
                mode == AcquireMode.SYNCED
                        ? "접견 동기화 폴더 " + dirs.receiveMeet() + " · 사진 동기화 폴더 " + dirs.receivePhoto()
                        : "사진 수신=접견 수신 폴더 공용(" + dirs.receiveMeet() + ")",
                mode == AcquireMode.SYNCED ? "씀" : "SYNCED 에서 씀", rulesLine(in));
        if (mode == AcquireMode.SYNCED && join == XvarmJoin.TRACE) {
            log.info("[Mode] SYNCED 에 xvarm-join=TRACE — 확보에는 FILEKEY 를 쓰지 않는다(추적 · 문의용으로만 조회에 붙인다)");
        }
        return acquirer;
    }

    /**
     * 동기화 폴더 규칙 한 줄 — 기동 로그 · 상태 API · 흐름 설명이 같은 문구를 쓴다.
     * 예: '이름 DOC_ID · 날짜 폴더 씀(최근 3일) · 대조 300초 간격 · 예산 30분 · 재처리 1회 · 끝 표식 안 봄 · 지우기 SUCCESS · 보관 7일 · 제외 [*.tmp, *.part, .*]'
     */
    public static String rulesLine(VoiceProperties.Inbound in) {
        return "이름 " + in.naming() + " · 날짜 폴더 " + (in.dateSubdir() ? "씀" : "안 씀") + "(최근 " + in.lookbackDays() + "일)"
                + " · 대조 " + in.reconcile().intervalSec() + "초 간격 · 예산 " + in.reconcile().budgetMin() + "분"
                + " · 재처리 " + in.reconcile().reopenRounds() + "회"
                + " · 끝 표식 " + (in.reconcile().doneMarker().isBlank() ? "안 봄" : in.reconcile().doneMarker())
                + " · 지우기 " + in.deleteAfter() + " · 보관 " + in.retentionDays() + "일 · 제외 " + in.ignorePatterns();
    }

    /** 동기화 방식 — 폴더 읽기 · 대조기 · 확보를 같은 KST 시계로 묶는다. */
    static SyncedFolderAcquirer synced(VoiceProperties props, VoiceDirState dirs, Clock clock) {
        InboundLocator locator = ListingInboundLocator.of(dirs, props, clock);
        ArrivalReconciler reconciler = new PollingArrivalReconciler(locator, props, clock,
                PollingArrivalReconciler.threadSleeper());
        return new SyncedFolderAcquirer(reconciler, locator, props, dirs, clock);
    }

    /**
     * 고를 수 없는 조합이면 사유와 함께 던진다 — 기동이 멈춘다.
     *
     * @throws IllegalStateException BROKER + XVARM 조인 없음 · SYNCED + MANIFEST
     */
    static void check(AcquireMode mode, XvarmJoin join, InboundNaming naming) {
        if (mode == AcquireMode.BROKER && join == XvarmJoin.NONE) {
            throw new IllegalStateException("voice.acquire.mode=BROKER 에는 voice.source.xvarm-join=TRACE 가 필요하다 — "
                    + "브로커가 FILEKEY(XVARM 저장 위치)로 원본을 찾는다. 기본이 NONE 이라 브로커 방식으로 되돌릴 때는 "
                    + "VOICE_ACQUIRE_MODE=BROKER 와 VOICE_XVARM_JOIN=TRACE 를 함께 준다");
        }
        if (mode == AcquireMode.SYNCED && naming == InboundNaming.MANIFEST) {
            throw new IllegalStateException("voice.inbound.naming=MANIFEST 는 아직 쓸 수 없다 — 보라미 목록 파일 형식이 정해지지 않았다(Q-a). "
                    + "DOC_ID 또는 ORIGINAL 로 둔다(VOICE_INBOUND_NAMING)");
        }
    }
}
