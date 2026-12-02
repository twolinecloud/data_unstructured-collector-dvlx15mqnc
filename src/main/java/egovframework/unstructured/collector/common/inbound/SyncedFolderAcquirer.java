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

/** 파일 확보 — 보라미 동기화 폴더 방식({@code voice.acquire.mode=SYNCED} · 2026-11-26 회의 D2 · D3 · 계획서 2-3). */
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
    /** ESB 후처리 — 대조로 도착이 확인된 파일을 정리 폴더로 옮긴다. 옮기는 일은 여기서만 한다. */
    private final InboundSorter sorter;

    public SyncedFolderAcquirer(ArrivalReconciler reconciler, InboundLocator locator, VoiceProperties props,
                                VoiceDirState dirs, Clock clock) {
        this.reconciler = reconciler;
        this.locator = locator;
        this.props = props;
        this.dirs = dirs;
        this.clock = clock;
        this.cleaner = new InboundCleaner(locator, props, clock);
        this.sorter = new InboundSorter(locator, props, clock);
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
        return sorter.sort(reconciler.reconcile(kind, waitKeys, onceKeys, budget, canceled, listener));
    }

    /** 후처리 한 줄 — 기동 로그가 쓴다(정리 폴더 또는 하지 않는 사유). */
    public String sortLine() {
        String why = sorter.disabledReason(InboundKind.MEET);
        if (why != null && why.equals(sorter.disabledReason(InboundKind.PHOTO))) {
            return why;
        }
        return "후처리 정리 폴더 접견 " + sortedLabel(InboundKind.MEET) + " · 사진 " + sortedLabel(InboundKind.PHOTO);
    }

    private String sortedLabel(InboundKind kind) {
        String why = sorter.disabledReason(kind);
        return why != null ? why : slash(locator.sortedRoot(kind));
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
                            + " (배치 앞 대조 결과 · 후처리면 정리 폴더 · 크기를 한 번 더 확인 · 내용은 고치지 않음)", "SHELL",
                    "ls -la '" + slash(a.path().getParent()) + "' | grep -i '" + key.lookupName(props.inbound().naming()) + "'",
                    a.path().getFileName() + " · " + a.size() + " bytes"
                            + (a.copies().isEmpty() ? "" : " · 다른 날짜 폴더 사본 " + a.copies().size() + "개(성공하면 함께 정리)"));
        }
        return a.path();
    }

    /** 받은 동기화 파일의 {@code base-dir} 상대 경로(예 {@code photo/20261129/{DOC_ID}.jpg} · 후처리 안 하면 {@code esb/photo/…}). 밖이면 절대 경로. */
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
        String sorted = sorter.disabledReason(InboundKind.PHOTO) == null ? " → " + slash(locator.sortedRoot(InboundKind.PHOTO)) : "";
        return "동기화 폴더(" + slash(locator.root(InboundKind.PHOTO)) + sorted + ")" + (sim ? " · SIM 검증" : "");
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

    /** 대조 결과에서 이 건의 파일을 집는다 — 실패 사유는 그대로 던지고(T4 사유), 도착한 파일은 크기를 한 번 더 본다. */
    Reconciled.Arrival take(InboundKey key, Reconciled reconciled, BooleanSupplier canceled) {
        VoiceProperties.InboundNaming naming = props.inbound().naming();
        Reconciled r = reconciled;
        if (r == null || !r.used() || !r.expected(key)) {
            log.warn("[Inbound:{}] 배치 앞 대조 목록에 없던 건 — {} · 지금 한 번 본다", key.kind(), key.expectedLabel(naming));
            r = sorter.sort(reconciler.reconcile(key.kind(), List.of(), List.of(key), WaitBudget.lookOnce(clock), canceled));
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
