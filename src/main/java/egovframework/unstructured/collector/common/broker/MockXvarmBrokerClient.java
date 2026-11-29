package egovframework.unstructured.collector.common.broker;

import egovframework.unstructured.collector.common.config.MockDatasetState;
import egovframework.unstructured.collector.common.config.VoiceDirState;
import egovframework.unstructured.collector.common.config.VoiceProperties;
import egovframework.unstructured.collector.common.model.VoiceTarget;
import egovframework.unstructured.collector.common.sync.EsbFileNamingPolicy;
import egovframework.unstructured.collector.common.util.SilentWav;
import egovframework.unstructured.collector.image.config.ImageProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** XVARM 브로커 Mock — 실제 추출 대신 재생 가능한 더미 WAV 파일을 수신 디렉터리에 만든다. */
@Log4j2
@Component
@RequiredArgsConstructor
public class MockXvarmBrokerClient implements XvarmBrokerClient {

    private final VoiceProperties props;
    private final VoiceDirState dirs;
    private final EsbFileNamingPolicy namingPolicy;
    private final MockDatasetState dataset;
    private final egovframework.unstructured.collector.common.config.VoiceModeState modeState;
    private final ImageProperties imageProps;

    @Override
    public ExtractResult extract(VoiceTarget target) {
        return extract(target, null);
    }

    @Override
    public ExtractResult extract(VoiceTarget target, String execId) {
        String requestId = "MOCKREQ-" + (execId == null ? "" : execId + "-") + target.idempotencyKey();
        Path dir = dirs.receiveDir(target.kind());
        Path file = dir.resolve(namingPolicy.expectedFileName(target, props.sync().namingPolicy()));
        try {
            Files.createDirectories(dir);
            byte[] wav = SilentWav.of(dataset.wavSeconds());
            byte[] body = maybeEncrypt(wav, target);
            Files.write(file, body, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
            log.info("[Broker:MOCK] 더미 파일 생성 — {} ({} bytes{})", file.getFileName(), body.length,
                    body == wav ? "" : ", 암호화");
            return new ExtractResult(requestId, file.toString(), body.length);
        } catch (IOException e) {
            throw new UncheckedIOException("Mock 브로커 파일 생성 실패: " + file, e);
        }
    }

    /** 파일 단건 — XVARM 원본 스토리지에 {@code fileKey} 경로의 파일이 있으면 그것을 받은 그대로 옮긴다. */
    @Override
    public ExtractResult extractFile(FileRequest req) {
        String requestId = "MOCKREQ-" + req.requestId();
        Path dir = dirs.receiveDir(egovframework.unstructured.collector.common.model.VoiceKind.MEET);   // 브로커 출력 = 접견 수신 폴더
        Path file = dir.resolve(req.fileName());
        try {
            Files.createDirectories(dir);
            Path src = sourceOf(req.fileKey());
            byte[] body = src != null ? Files.readAllBytes(src)
                    : maybeEncrypt(egovframework.unstructured.collector.common.util.SampleImage.jpeg(req.requestId()),
                            imageProps.decrypt() == ImageProperties.Decrypt.ENC_YN);
            Files.write(file, body, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
            log.info("[Broker:MOCK] 파일 추출 — {} ({} bytes{})", file.getFileName(), body.length,
                    src != null ? ", XVARM 원본 복사" : ", 더미 이미지");
            return new ExtractResult(requestId, file.toString(), body.length);
        } catch (IOException e) {
            throw new UncheckedIOException("Mock 브로커 파일 생성 실패: " + file, e);
        }
    }

    /** 접견 녹음 본문 — {@link #extract} 가 떨구는 것과 같은 더미(복호화 REAL · 암호화 대상이면 암호화). */
    public byte[] meetBody(VoiceTarget target) {
        return maybeEncrypt(SilentWav.of(dataset.wavSeconds()), target);
    }

    /** 사진 본문 — 시뮬레이션 · 더미 원본과 같은 더미 사진({@code SampleImage.jpeg(교정번호)} · SIM 검증이 이 해시를 본다). */
    public byte[] photoBody(String seed, boolean encrypted) {
        return maybeEncrypt(egovframework.unstructured.collector.common.util.SampleImage.jpeg(seed),
                encrypted && imageProps.decrypt() == ImageProperties.Decrypt.ENC_YN);
    }

    /** 파일키가 가리키는 원본 — 없거나 경로로 읽히지 않으면 null. */
    private static Path sourceOf(String fileKey) {
        if (fileKey == null || fileKey.isBlank()) {
            return null;
        }
        try {
            Path p = Path.of(fileKey);
            return Files.isRegularFile(p) ? p : null;
        } catch (Exception e) {
            return null;
        }
    }

    private byte[] maybeEncrypt(byte[] plain, boolean encrypted) {
        if (modeState.decrypt() != VoiceProperties.DecryptMode.REAL || !encrypted) {
            return plain;
        }
        String keyPath = props.decrypt().rvsKeyPath();
        if (!org.springframework.util.StringUtils.hasText(keyPath)) {
            return plain;
        }
        try {
            return egovframework.unstructured.collector.common.decrypt.MediaDecryptor
                    .fromKeyFile(Path.of(keyPath.trim())).encrypt(plain);
        } catch (Exception e) {
            log.warn("[Broker:MOCK] 더미 암호화 실패 — 평문으로 둡니다 ({})", e.getMessage());
            return plain;
        }
    }

    /** 복호화가 REAL 이고 이 건이 암호화 대상이면 실제로 암호화해 준다. */
    private byte[] maybeEncrypt(byte[] plain, VoiceTarget target) {
        if (modeState.decrypt() != VoiceProperties.DecryptMode.REAL || !target.encrypted()) {
            return plain;
        }
        String keyPath = props.decrypt().rvsKeyPath();
        if (!org.springframework.util.StringUtils.hasText(keyPath)) {
            log.warn("[Broker:MOCK] 복호화 REAL 인데 키 경로가 없어 평문으로 둡니다 — voice.decrypt.rvs-key-path");
            return plain;
        }
        try {
            return egovframework.unstructured.collector.common.decrypt.MediaDecryptor
                    .fromKeyFile(Path.of(keyPath.trim())).encrypt(plain);
        } catch (Exception e) {
            log.warn("[Broker:MOCK] 더미 암호화 실패 — 평문으로 둡니다 ({})", e.getMessage());
            return plain;
        }
    }

    @Override
    public String mode() {
        return "MOCK";
    }
}
