package egovframework.unstructured.collector.common.sync;

import egovframework.unstructured.collector.common.config.VoiceDirState;
import egovframework.unstructured.collector.common.config.VoiceProperties;
import egovframework.unstructured.collector.common.model.VoiceTarget;
import egovframework.unstructured.collector.common.util.SilentWav;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** 테스트 전용 가짜 전화 파일(2026-12-14 운영 코드에서 옮김) — ESB 자리에 먼저 꽂혀 더미 WAV 를 떨군다. */
@Log4j2
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
@RequiredArgsConstructor
public class MockPhoneFileProvider implements PhoneFileProvider {

    /** 더미 WAV 길이(초). */
    private static final int WAV_SECONDS = 2;

    private final VoiceProperties props;
    private final VoiceDirState dirs;
    private final EsbFileNamingPolicy namingPolicy;
    private final egovframework.unstructured.collector.common.config.VoiceModeState modeState;
    /** 운영 보호 — 운영 프로필에서는 더미 전화 파일을 만들지 않는다. */
    private final egovframework.unstructured.collector.common.config.TestRunGuard testRunGuard;

    @Override
    public void request(VoiceTarget target) {
        if (testRunGuard.blocked()) {
            // 실제 통화 행에 무음 더미를 붙여 보내지 않는다 — 이 건은 실패로 남고 전화 연계 준비 뒤 긴급 재처리로 다시 돈다
            throw new IllegalStateException("운영 환경에서는 더미 전화 파일을 만들지 않습니다 — 전화 연계(ESB) 준비 뒤 VOICE_PHONE_MODE=ESB");
        }
        Path dir = dirs.receiveDir(target.kind());
        Path file = dir.resolve(namingPolicy.expectedFileName(target, props.sync().namingPolicy()));
        try {
            Files.createDirectories(dir);
            byte[] wav = SilentWav.of(WAV_SECONDS);
            byte[] body = maybeEncrypt(wav, target);
            Files.write(file, body, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
            log.info("[PhoneFile:MOCK] 더미 파일 생성 — {} ({} bytes{})", file.getFileName(), body.length,
                    body == wav ? "" : ", 암호화");
        } catch (IOException e) {
            throw new UncheckedIOException("Mock 전화 파일 생성 실패: " + file, e);
        }
    }

    /** 복호화가 REAL 이고 이 건이 암호화 대상이면 실제로 암호화해 준다 — 접견 동기화 파일과 같은 규약. */
    private byte[] maybeEncrypt(byte[] plain, VoiceTarget target) {
        if (modeState.decrypt() != VoiceProperties.DecryptMode.REAL || !target.encrypted()) {
            return plain;
        }
        String keyPath = props.decrypt().rvsKeyPath();
        if (!org.springframework.util.StringUtils.hasText(keyPath)) {
            log.warn("[PhoneFile:MOCK] 복호화 REAL 인데 키 경로가 없어 평문으로 둡니다 — voice.decrypt.rvs-key-path");
            return plain;
        }
        try {
            return egovframework.unstructured.collector.common.decrypt.MediaDecryptor
                    .fromKeyFile(Path.of(keyPath.trim())).encrypt(plain);
        } catch (Exception e) {
            log.warn("[PhoneFile:MOCK] 더미 암호화 실패 — 평문으로 둡니다 ({})", e.getMessage());
            return plain;
        }
    }

    @Override
    public String mode() {
        return "ESB";
    }
}
