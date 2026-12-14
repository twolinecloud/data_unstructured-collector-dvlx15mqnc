package egovframework.unstructured.collector.common.decrypt;

import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.MapPropertySource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Map;

/**
 * 테스트 컨텍스트에서만 도는 훅 — 접견 · 사진 복호화 시험 키를 임시 파일로 만들어 {@code VOICE_RVS_KEY_PATH} 로 준다.
 * 키는 레포에 두지 않는다(2026-12-14 rvs_key.txt 삭제). 가장 낮은 우선순위라 실제 환경변수 ·
 * {@code voice.decrypt.rvs-key-path} 를 직접 주는 시험이 이긴다. 시험 시드가 같은 키로 암호화하고 배치가 같은 키로 푼다.
 */
public class TestDecryptKeyInitializer implements ApplicationContextInitializer<ConfigurableApplicationContext> {

    private static final String ALNUM = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";

    private static volatile Path keyFile;

    @Override
    public void initialize(ConfigurableApplicationContext ctx) {
        ctx.getEnvironment().getPropertySources().addLast(new MapPropertySource(
                "testDecryptKey", Map.of("VOICE_RVS_KEY_PATH", keyFile().toString())));
    }

    /** JVM 한 번에 한 키 — 캐시된 여러 컨텍스트가 같은 키를 본다. */
    private static synchronized Path keyFile() {
        if (keyFile == null) {
            try {
                Path f = Files.createTempFile("test-rvs-key-", ".txt");
                f.toFile().deleteOnExit();
                Files.writeString(f, String.join("\n",
                        "secretkey=" + random(32), "iv=" + random(16), "algorithm=AES",
                        "ciphermode=CBC", "padding=PKCS5Padding", "charset=UTF-8"), StandardCharsets.UTF_8);
                keyFile = f;
            } catch (IOException e) {
                throw new UncheckedIOException("시험 복호화 키를 만들지 못했다", e);
            }
        }
        return keyFile;
    }

    private static String random(int n) {
        SecureRandom r = new SecureRandom();
        StringBuilder sb = new StringBuilder(n);
        for (int i = 0; i < n; i++) {
            sb.append(ALNUM.charAt(r.nextInt(ALNUM.length())));
        }
        return sb.toString();
    }
}
