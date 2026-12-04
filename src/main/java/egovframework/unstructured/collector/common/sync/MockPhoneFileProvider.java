package egovframework.unstructured.collector.common.sync;

import egovframework.unstructured.collector.common.config.MockDatasetState;
import egovframework.unstructured.collector.common.config.VoiceDirState;
import egovframework.unstructured.collector.common.config.VoiceProperties;
import egovframework.unstructured.collector.common.model.VoiceTarget;
import egovframework.unstructured.collector.common.util.SilentWav;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** 전화 파일 Mock — ESB 대신 더미 WAV 를 수신 디렉터리에 떨군다. */
@Log4j2
@Component
@RequiredArgsConstructor
public class MockPhoneFileProvider implements PhoneFileProvider {

    private final VoiceProperties props;
    private final VoiceDirState dirs;
    private final EsbFileNamingPolicy namingPolicy;
    private final MockDatasetState dataset;
    private final egovframework.unstructured.collector.common.config.VoiceModeState modeState;
    /** 더미 키 표식(CF) 장애 — 이 건의 파일 연계를 한 번만 거부한다. 운영 프로필에서는 아무 일도 하지 않는다. */
    private final egovframework.unstructured.collector.mock.ScenarioFaults scenarioFaults;
    /** 운영 보호 — 운영 프로필에서는 더미 전화 파일을 만들지 않는다. */
    private final egovframework.unstructured.collector.common.config.TestRunGuard testRunGuard;

    @Override
    public void request(VoiceTarget target) {
        if (testRunGuard.blocked()) {
            // 실제 통화 행에 무음 더미를 붙여 보내지 않는다 — 이 건은 실패로 남고 전화 연계 준비 뒤 긴급 재처리로 다시 돈다
            throw new IllegalStateException("운영 환경에서는 더미 전화 파일을 만들지 않습니다 — 전화 연계(ESB) 준비 뒤 VOICE_PHONE_MODE=ESB");
        }
        if (scenarioFaults.failOnce(egovframework.unstructured.collector.mock.FailureScenario.COLLECT_FAIL,
                target.idempotencyKey())) {
            // 파일을 안 만들어 두면 수신 대기 제한(개발계 300초)까지 멈춰 있게 된다 — 제공자가 거부한 것으로 곧바로 끊는다
            throw new IllegalStateException("전화 파일 연계 실패 — 제공자(MOCK)가 이 건을 거부했습니다 [더미 시나리오 COLLECT_FAIL · 1회]");
        }
        Path dir = dirs.receiveDir(target.kind());
        Path file = dir.resolve(namingPolicy.expectedFileName(target, props.sync().namingPolicy()));
        try {
            Files.createDirectories(dir);
            byte[] wav = SilentWav.of(dataset.wavSeconds());
            byte[] body = maybeEncrypt(wav, target);
            Files.write(file, body, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
            log.info("[PhoneFile:MOCK] 더미 파일 생성 — {} ({} bytes{})", file.getFileName(), body.length,
                    body == wav ? "" : ", 암호화");
        } catch (IOException e) {
            throw new UncheckedIOException("Mock 전화 파일 생성 실패: " + file, e);
        }
    }

    /** 복호화가 REAL 이고 이 건이 암호화 대상이면 실제로 암호화해 준다 — 접견 동기화 흉내(SimInboundSync)와 같은 규약. */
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
        return "MOCK";
    }
}
