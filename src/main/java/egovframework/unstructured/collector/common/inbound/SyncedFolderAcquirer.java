package egovframework.unstructured.collector.common.inbound;

import egovframework.unstructured.collector.common.config.VoiceDirState;
import egovframework.unstructured.collector.common.config.VoiceProperties;
import egovframework.unstructured.collector.common.model.VoiceFile;
import egovframework.unstructured.collector.common.model.VoiceTarget;
import egovframework.unstructured.collector.common.util.AudioFormatDetector;
import lombok.extern.log4j.Log4j2;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.Collection;
import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * 파일 확보 — <b>보라미 동기화 폴더 방식</b>({@code voice.acquire.mode=SYNCED} · 2026-11-26 회의 D2 · D3 · 계획서 2-3).
 * 보라미 배치가 전용 폴더({@code receive-meet} · {@code receive-photo})에 미리 넣어 준 파일을 <b>읽기만</b> 한다.
 *
 * <ol>
 *   <li><b>배치 앞 대조</b>({@link #prepare}) — 받을 건 전부를 폴더 목록과 한 번에 맞춘다({@link PollingArrivalReconciler}).
 *       건마다 폴더를 보지 않는다</li>
 *   <li><b>건마다</b>({@link #acquireMeet} · {@link #acquirePhoto}) — 대조 결과에서 파일을 집고 크기를 한 번 더 본다.
 *       대조 뒤 크기가 바뀌었으면 보라미가 덮어쓰는 중이라 받지 않는다. 대조 목록에 없던 건(대조 뒤 재처리 보존물이 사라진 경우 등)은
 *       그 자리에서 한 번만 본다</li>
 * </ol>
 *
 * <p><b>옮기거나 고치지 않는다</b> — 복호화 산출물은 작업 폴더에 따로 생긴다. 받은 파일은 원본이라 건마다 지우지 않는다
 * ({@link #ownsReceivedFile()} = false). 배치 끝 정리({@link #cleanUp} · {@link InboundCleaner})가 끝난 건만 DOC_ID 로 지우고
 * 오래 남은 파일을 보관 기간대로 청소한다. 브로커 방식의 요청 전 잔재 삭제({@code clearStale})는 이 길에 없다 — 그 파일이 보라미가
 * 넣어 준 원본이라 지우면 다시 받을 길이 없다.</p>
 *
 * <p>빈은 {@code InboundConfig} 가 만든다(확보 방식을 고르는 곳이 한 군데여야 한다).</p>
 */
@Log4j2
public class SyncedFolderAcquirer implements SourceFileAcquirer {

    private final ArrivalReconciler reconciler;
    private final InboundLocator locator;
    private final VoiceProperties props;
    /** 사진 매핑 {@code filekey} 의 상대 경로 기준({@code base-dir}). */
    private final VoiceDirState dirs;
    /** KST 시계 — 대조기와 같은 것. 예산 마감 시각을 같은 기준으로 잡는다. */
    private final Clock clock;
    /** 배치 끝 정리 — 끝난 건 삭제 · 보관 기간 청소(2-5). 지우는 일은 여기서만 한다. */
    private final InboundCleaner cleaner;

    public SyncedFolderAcquirer(ArrivalReconciler reconciler, InboundLocator locator, VoiceProperties props,
                                VoiceDirState dirs, Clock clock) {
        this.reconciler = reconciler;
        this.locator = locator;
        this.props = props;
        this.dirs = dirs;
        this.clock = clock;
        this.cleaner = new InboundCleaner(locator, props, clock);
    }

    @Override
    public String mode() {
        return "SYNCED(" + props.inbound().naming() + ")";
    }

    /** DOC_ID(이름 규칙에 따라 원본 파일명)로 찾는다 — FILEKEY 는 필요 없다. */
    @Override
    public boolean requiresFileKey() {
        return false;
    }

    @Override
    public boolean reconcilesBatch() {
        return true;
    }

    /** 보라미 원본이다 — 건마다 지우지 않는다. */
    @Override
    public boolean ownsReceivedFile() {
        return false;
    }

    @Override
    public WaitBudget openBudget(WaitPolicy policy) {
        return policy.open(props.inbound().reconcile(), clock);
    }

    @Override
    public Reconciled prepare(InboundKind kind, Collection<InboundKey> waitKeys, Collection<InboundKey> onceKeys,
                              WaitBudget budget, BooleanSupplier canceled, ArrivalReconciler.RoundListener listener) {
        return reconciler.reconcile(kind, waitKeys, onceKeys, budget, canceled, listener);
    }

    @Override
    public VoiceFile acquireMeet(VoiceTarget target, String execId, Reconciled reconciled, BooleanSupplier canceled) {
        Reconciled.Arrival a = take(InboundKey.meet(target), reconciled, canceled);
        // 파일명이 DOC_ID 라 확장자가 원본과 다를 수 있다 — 매직 넘버를 먼저 본다(암호문이면 원본 파일명으로)
        String format;
        try {
            format = AudioFormatDetector.detect(a.path(), target.srcFileName());
        } catch (IOException e) {
            throw new IllegalStateException("동기화 파일을 읽지 못했다 — " + a.path().getFileName() + " (" + e.getMessage() + ")", e);
        }
        log.info("[Track:MEET] ③ 동기화 폴더에서 확보 — {} · {} ({} bytes, format={})", target.shortId(),
                a.path().getFileName(), a.size(), format);
        return new VoiceFile(target, a.path(), a.size(), format, false);
    }

    @Override
    public Path acquirePhoto(PhotoRequest req, Reconciled reconciled, BooleanSupplier canceled, TraceSink trace) {
        InboundKey key = req.inbound();
        Reconciled.Arrival a = take(key, reconciled, canceled);
        if (trace != null) {
            trace.add("동기화 폴더에서 찾기 — " + key.expectedLabel(props.inbound().naming())
                            + " (배치 앞 대조 결과 · 크기를 한 번 더 확인 · 옮기거나 고치지 않음)", "SHELL",
                    "ls -la '" + slash(a.path().getParent()) + "' | grep -i '" + key.lookupName(props.inbound().naming()) + "'",
                    a.path().getFileName() + " · " + a.size() + " bytes"
                            + (a.copies().isEmpty() ? "" : " · 다른 날짜 폴더 사본 " + a.copies().size() + "개(성공하면 함께 정리)"));
        }
        return a.path();
    }

    /** 받은 동기화 파일의 {@code base-dir} 상대 경로(예 {@code esb/photo/20261129/{DOC_ID}.jpg}). 밖이면 절대 경로. */
    @Override
    public String photoRecordKey(PhotoRequest req, Path received) {
        Path p = received.toAbsolutePath().normalize();
        try {
            Path base = Path.of(dirs.baseDir()).toAbsolutePath().normalize();
            if (p.startsWith(base) && !p.equals(base)) {
                return slash(base.relativize(p));
            }
        } catch (RuntimeException e) {
            log.debug("[Inbound] 상대 경로를 만들지 못해 절대 경로로 남긴다 — {} ({})", p.getFileName(), e.toString());
        }
        return slash(p);
    }

    @Override
    public String photoSourceLabel(boolean sim) {
        return "동기화 폴더(" + slash(locator.root(InboundKind.PHOTO)) + ")" + (sim ? " · SIM 검증" : "");
    }

    /** 끝난 건의 동기화 파일을 지우고 보관 기간 청소를 한다({@link InboundCleaner}). 예외를 밖으로 던지지 않는다. */
    @Override
    public InboundCleaner.Report cleanUp(InboundKind kind, Collection<InboundKey> done) {
        try {
            return cleaner.cleanUp(kind, done);
        } catch (RuntimeException e) {
            log.warn("[Inbound:{}] 배치 끝 정리가 깨졌다(배치 결과는 그대로) — {}", kind, e.toString());
            return new InboundCleaner.Report(0, 0, 0, 0, 0, "정리 실패 — " + e.getClass().getSimpleName());
        }
    }

    /**
     * 대조 결과에서 이 건의 파일을 집는다 — 실패 사유는 그대로 던지고(T4 사유), 도착한 파일은 크기를 한 번 더 본다.
     * 대조 목록에 없던 건은 지금 한 번만 본다(기다리지 않는다).
     */
    Reconciled.Arrival take(InboundKey key, Reconciled reconciled, BooleanSupplier canceled) {
        VoiceProperties.InboundNaming naming = props.inbound().naming();
        Reconciled r = reconciled;
        if (r == null || !r.used() || !r.expected(key)) {
            log.warn("[Inbound:{}] 배치 앞 대조 목록에 없던 건 — {} · 지금 한 번 본다", key.kind(), key.expectedLabel(naming));
            r = reconciler.reconcile(key.kind(), List.of(), List.of(key), WaitBudget.lookOnce(clock), canceled);
        }
        String why = r.failure(key).orElse(null);
        if (why != null) {
            throw new IllegalStateException(why);
        }
        Reconciled.Arrival a = r.arrival(key).orElseThrow(() ->
                new IllegalStateException("동기화 폴더 대조 결과가 없다 — " + key.expectedLabel(naming)));
        long now = sizeOf(a.path());
        if (now < 0) {
            throw new IllegalStateException("동기화 파일이 대조 뒤 사라졌다 — " + a.path().getFileName());
        }
        if (now != a.size()) {
            throw new IllegalStateException(PollingArrivalReconciler.WRITING + " — " + a.path().getFileName()
                    + " (대조 때 " + a.size() + " → 지금 " + now + " bytes)");
        }
        return a;
    }

    /** 지금 크기 — 사라졌으면 -1. 경로는 대조 때 폴더 목록에서 얻은 것이다. */
    private static long sizeOf(Path p) {
        try {
            return Files.size(p);
        } catch (IOException | SecurityException e) {
            return -1L;
        }
    }

    private static String slash(Path p) {
        return p == null ? "(없음)" : p.toString().replace('\\', '/');
    }
}
