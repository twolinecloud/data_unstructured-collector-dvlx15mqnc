package egovframework.unstructured.collector.fixture;

import egovframework.unstructured.collector.common.config.TestDatasetState;
import egovframework.unstructured.collector.common.config.VoiceModeState;
import egovframework.unstructured.collector.common.config.VoiceProperties;
import egovframework.unstructured.collector.common.decrypt.MediaDecryptor;
import egovframework.unstructured.collector.common.model.VoiceTarget;
import egovframework.unstructured.collector.common.util.SampleImage;
import egovframework.unstructured.collector.common.util.SilentWav;
import egovframework.unstructured.collector.image.config.ImageProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.nio.file.Path;

/** 보라미 동기화 흉내({@link TestInboundSync})가 넣을 파일 본문 — 시험 데이터 · 더미 원본과 같은 더미 녹음 · 사진(개발계 · 로컬 전용). */
@Log4j2
@Component
@Profile({"dev", "local"})
@RequiredArgsConstructor
public class TestMediaBodies {

    private final VoiceProperties props;
    private final TestDatasetState dataset;
    private final VoiceModeState modeState;
    private final ImageProperties imageProps;

    /** 접견 녹음 본문 — 무음 WAV(복호화 REAL · 암호화 대상이면 시험 키로 암호화). */
    public byte[] meetBody(VoiceTarget target) {
        return maybeEncrypt(SilentWav.of(dataset.wavSeconds()), target.encrypted(), true);
    }

    /** 사진 본문 — 더미 사진({@code SampleImage.jpeg(교정번호)} · 시험 검증이 이 해시를 본다). 사진 평문 정책(image.decrypt=SKIP)이면 평문. */
    public byte[] photoBody(String seed, boolean encrypted) {
        return maybeEncrypt(SampleImage.jpeg(seed), encrypted && imageProps.decrypt() == ImageProperties.Decrypt.ENC_YN, false);
    }

    /** 복호화가 REAL 이고 암호화 대상이면 {@code voice.decrypt.rvs-key-path} 키로 실제로 암호화한다 — 키가 없거나 깨지면 평문. */
    private byte[] maybeEncrypt(byte[] plain, boolean encrypted, boolean warnNoKey) {
        if (modeState.decrypt() != VoiceProperties.DecryptMode.REAL || !encrypted) {
            return plain;
        }
        String keyPath = props.decrypt().rvsKeyPath();
        if (!StringUtils.hasText(keyPath)) {
            if (warnNoKey) {
                log.warn("[TestInbound] 복호화 REAL 인데 키 경로가 없어 평문으로 둡니다 — voice.decrypt.rvs-key-path");
            }
            return plain;
        }
        try {
            return MediaDecryptor.fromKeyFile(Path.of(keyPath.trim())).encrypt(plain);
        } catch (Exception e) {
            log.warn("[TestInbound] 더미 암호화 실패 — 평문으로 둡니다 ({})", e.getMessage());
            return plain;
        }
    }
}
