package egovframework.unstructured.collector.common.sync;

import egovframework.unstructured.collector.common.config.VoiceDirState;
import egovframework.unstructured.collector.common.config.VoiceProperties;
import egovframework.unstructured.collector.common.model.VoiceFile;
import egovframework.unstructured.collector.common.model.VoiceKind;
import egovframework.unstructured.collector.common.model.VoiceTarget;
import egovframework.unstructured.collector.common.util.AudioFormatDetector;
import egovframework.unstructured.collector.common.util.StaleFiles;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

/** ESB 가 동기화해 준 파일이 도착했는지 보고, 쓰기가 끝났는지까지 확인한 뒤 넘긴다. */
@Log4j2
@Component
@RequiredArgsConstructor
public class FileArrivalWatcher {

    private final VoiceProperties props;
    private final VoiceDirState dirs;
    private final EsbFileNamingPolicy namingPolicy;

    /** 중단 문구 — 배치·화면이 '중단' 으로 알아본다. */
    public static final String CANCELED = "중단됨 — 수신 파일 대기 중 사용자가 멈췄습니다";

    /** 파일명을 정책으로 추측해 기다린다. 공급자가 이름을 알려주지 않는 경우(전화)에 쓴다. */
    public VoiceFile await(VoiceTarget target) {
        return await(target, null);
    }

    public VoiceFile await(VoiceTarget target, String hintFileName) {
        return await(target, hintFileName, () -> false);
    }

    /** 대상에 해당하는 파일이 수신 디렉터리에 나타날 때까지 기다린다. */
    public VoiceFile await(VoiceTarget target, String hintFileName, BooleanSupplier canceled) {
        Path dir = dirFor(target.kind());
        String name = StringUtils.hasText(hintFileName)
                ? hintFileName
                : namingPolicy.expectedFileName(target, props.sync().namingPolicy());
        Path file = dir.resolve(name);

        long deadline = System.currentTimeMillis() + props.sync().waitTimeoutSec() * 1000L;
        while (System.currentTimeMillis() < deadline) {
            if (arrived(dir, name) && isStable(file)) {
                return describe(target, file);
            }
            stopIfCanceled(canceled, name);
            sleep(Math.max(props.sync().stableCheckMs() / 2, 200));
        }
        // 무엇을 기다렸는지만 적으면 원인을 못 찾는다 — 폴더에 지금 무엇이 있는지까지 같이 남긴다.
        List<String> present = StaleFiles.names(dir);
        throw new IllegalStateException("수신 파일 대기 타임아웃 — %s (%d초, dir=%s) · 폴더 현황: %s"
                .formatted(name, props.sync().waitTimeoutSec(), dir,
                        present.isEmpty() ? "비어 있음(아무도 파일을 만들지 않았다)" : present));
    }

    /** 추출을 지시하기 직전에 호출한다 — 그 이름에 남아 있는 지난 배치의 파일을 치운다. */
    public boolean clearStale(VoiceTarget target) {
        if (target.kind() == VoiceKind.MEET && refuseOutsideBroker("접견 " + target.shortId())) {
            return false;
        }
        Path file = dirFor(target.kind())
                .resolve(namingPolicy.expectedFileName(target, props.sync().namingPolicy()));
        if (!Files.exists(file)) {
            return false;
        }
        log.warn("[Sync] 지난 배치의 잔재를 치운다 — {} (요청 전부터 있던 파일)", file.getFileName());
        StaleFiles.delete(file);
        return true;
    }

    /** 정해진 폴더에 정해진 이름의 파일이 도착해 안정될 때까지 기다린다 — 대상 모델 없이(수용자 이미지). */
    public Path awaitFile(Path dir, String fileName, BooleanSupplier canceled) {
        Path file = dir.resolve(fileName);
        long deadline = System.currentTimeMillis() + props.sync().waitTimeoutSec() * 1000L;
        while (System.currentTimeMillis() < deadline) {
            if (arrived(dir, fileName) && isStable(file)) {
                return file;
            }
            stopIfCanceled(canceled, fileName);
            sleep(Math.max(props.sync().stableCheckMs() / 2, 200));
        }
        List<String> present = StaleFiles.names(dir);
        throw new IllegalStateException("수신 파일 대기 타임아웃 — %s (%d초, dir=%s) · 폴더 현황: %s"
                .formatted(fileName, props.sync().waitTimeoutSec(), dir,
                        present.isEmpty() ? "비어 있음(아무도 파일을 만들지 않았다)" : present));
    }

    /** 요청 직전 — 그 이름에 남아 있는 지난 요청의 파일을 치운다({@link #clearStale(VoiceTarget)} 와 같은 원칙). */
    public boolean clearStale(Path dir, String fileName) {
        if (refuseOutsideBroker("사진 " + fileName)) {
            return false;
        }
        Path file = dir.resolve(fileName);
        if (!Files.exists(file)) {
            return false;
        }
        log.warn("[Sync] 지난 요청의 잔재를 치운다 — {} (요청 전부터 있던 파일)", file.getFileName());
        StaleFiles.delete(file);
        return true;
    }

    /** 브로커 방식이 아니면 참 — 요청 전 잔재 삭제를 거절한다. */
    private boolean refuseOutsideBroker(String what) {
        VoiceProperties.AcquireMode mode = props.acquire() == null
                ? VoiceProperties.AcquireMode.BROKER : props.acquire().mode();
        if (mode == VoiceProperties.AcquireMode.BROKER) {
            return false;
        }
        log.error("[Sync] 요청 전 잔재 삭제를 거절한다 — {} (voice.acquire.mode={} · 동기화 폴더의 파일은 원본이라 지우지 않는다)",
                what, mode);
        return true;
    }

    /** 이미 와 있는지만 즉시 확인한다(대기 없음). */
    public boolean isArrived(VoiceTarget target) {
        return arrived(dirFor(target.kind()),
                namingPolicy.expectedFileName(target, props.sync().namingPolicy()));
    }

    private Path dirFor(VoiceKind kind) {
        return dirs.receiveDir(kind);
    }

    /** 파일이 도착했는가 — 디렉터리를 읽어서 확인한다. */
    private boolean arrived(Path dir, String name) {
        try (Stream<Path> s = Files.list(dir)) {
            return s.anyMatch(p -> name.equals(p.getFileName().toString()));
        } catch (IOException e) {
            // 폴더가 아직 없을 수 있다 — 실패가 아니라 '아직'이다.
            return false;
        }
    }

    /** 크기가 {@code stableCheckMs} 동안 변하지 않으면 쓰기가 끝난 것으로 본다. */
    private boolean isStable(Path file) {
        try {
            long first = Files.size(file);
            if (first <= 0) {
                return false;
            }
            sleep(props.sync().stableCheckMs());
            return Files.size(file) == first;
        } catch (IOException e) {
            // 아직 쓰는 중이면 예외가 날 수 있다 — 실패가 아니라 '아직'이다.
            return false;
        }
    }

    private VoiceFile describe(VoiceTarget target, Path file) {
        try {
            long size = Files.size(file);
            // 파일명이 .DAT 일 수 있으므로 매직 넘버를 먼저 본다.
            String format = AudioFormatDetector.detect(file, target.srcFileName());
            log.info("[Sync] 파일 확인 — {} ({} bytes, format={})", file.getFileName(), size, format);
            return new VoiceFile(target, file, size, format, false);
        } catch (IOException e) {
            throw new IllegalStateException("수신 파일 확인 실패: " + file, e);
        }
    }

    private static void stopIfCanceled(BooleanSupplier canceled, String name) {
        if (canceled != null && canceled.getAsBoolean()) {
            log.info("[Sync] 수신 대기 중단 — {} (사용자 중단 요청)", name);
            throw new IllegalStateException(CANCELED + " (" + name + ")");
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("파일 대기 중 인터럽트", e);
        }
    }
}
