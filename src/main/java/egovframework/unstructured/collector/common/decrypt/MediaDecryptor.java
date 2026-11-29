package egovframework.unstructured.collector.common.decrypt;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.GeneralSecurityException;
import java.util.LinkedHashMap;
import java.util.Map;

/** 음성 파일 복호화 — AES/CBC/PKCS5Padding. */
public final class MediaDecryptor {

    /** 스트리밍 버퍼. 작으면 호출이 잦고 크면 파드 메모리를 먹는다 — 64KB 면 둘 다 아니다. */
    private static final int BUFFER = 64 * 1024;

    /** AES 가 받는 키 길이(바이트) — 128 · 192 · 256 비트. */
    private static final int[] AES_KEY_BYTES = {16, 24, 32};

    private final String transformation;
    private final SecretKeySpec key;
    private final IvParameterSpec iv;
    private final int keyBytes;

    private MediaDecryptor(String transformation, SecretKeySpec key, IvParameterSpec iv, int keyBytes) {
        this.transformation = transformation;
        this.key = key;
        this.iv = iv;
        this.keyBytes = keyBytes;
    }

    // ── 생성 ──────────────────────────────────────────────────────────────

    /** 키 파일({@code rvs_key.txt})에서 만든다. */
    public static MediaDecryptor fromKeyFile(Path keyFile) {
        if (keyFile == null || !Files.isRegularFile(keyFile)) {
            throw new IllegalStateException("복호화 키 파일이 없습니다 — " + keyFile
                    + " (voice.decrypt.rvs-key-path 를 확인하십시오)");
        }
        Map<String, String> p = new LinkedHashMap<>();
        try {
            for (String line : Files.readAllLines(keyFile, StandardCharsets.UTF_8)) {
                String s = line.strip();
                if (s.isEmpty() || s.startsWith("#")) {
                    continue;
                }
                int eq = s.indexOf('=');
                if (eq > 0) {
                    p.put(s.substring(0, eq).strip().toLowerCase(), s.substring(eq + 1).strip());
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("복호화 키 파일을 읽지 못했습니다 — " + keyFile + " (" + e.getMessage() + ")", e);
        }
        String secret = required(p, "secretkey", keyFile);
        String ivText = required(p, "iv", keyFile);
        return of(secret, ivText,
                p.getOrDefault("algorithm", "AES"),
                p.getOrDefault("ciphermode", "CBC"),
                p.getOrDefault("padding", "PKCS5Padding"),
                Charset.forName(p.getOrDefault("charset", "UTF-8")));
    }

    /** 값으로 직접 만든다(테스트·다른 경로용). */
    public static MediaDecryptor of(String secretKey, String ivText,
                                    String algorithm, String cipherMode, String padding, Charset charset) {
        byte[] k = secretKey.getBytes(charset);
        byte[] v = ivText.getBytes(charset);
        if ("AES".equalsIgnoreCase(algorithm) && !isAesKeyLength(k.length)) {
            throw new IllegalStateException(
                    "AES 키 길이가 맞지 않습니다 — %d바이트 (16·24·32 중 하나여야 합니다). 키 앞뒤 공백이나 개행을 확인하십시오"
                            .formatted(k.length));
        }
        // CBC 의 IV 는 블록 길이와 같아야 한다.
        if ("CBC".equalsIgnoreCase(cipherMode) && v.length != 16) {
            throw new IllegalStateException(
                    "IV 길이가 맞지 않습니다 — %d바이트 (CBC 는 16바이트여야 합니다)".formatted(v.length));
        }
        String transformation = algorithm + "/" + cipherMode + "/" + padding;
        try {
            Cipher.getInstance(transformation);      // 기동 시점에 깨뜨린다 — 첫 배치에서 알면 늦다
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("지원하지 않는 암호 방식입니다 — " + transformation, e);
        }
        return new MediaDecryptor(transformation, new SecretKeySpec(k, algorithm), new IvParameterSpec(v), k.length);
    }

    // ── 복호화 ────────────────────────────────────────────────────────────

    /** 파일을 풀어 {@code dest} 에 쓴다. */
    public long decryptToFile(Path src, Path dest) throws IOException, GeneralSecurityException {
        Files.createDirectories(dest.getParent());
        Path tmp = dest.resolveSibling(dest.getFileName() + ".part");
        long written;
        try {
            try (InputStream in = Files.newInputStream(src);
                 OutputStream out = Files.newOutputStream(tmp)) {
                written = decryptStream(in, out);
            }
            Files.move(tmp, dest, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | GeneralSecurityException | RuntimeException e) {
            Files.deleteIfExists(tmp);
            throw e;
        }
        return written;
    }

    /** 스트림을 풀어 쓴다. {@code update} 로 흘려보내다 마지막에 {@code doFinal} 로 패딩을 확인한다. */
    public long decryptStream(InputStream in, OutputStream out) throws IOException, GeneralSecurityException {
        Cipher cipher = Cipher.getInstance(transformation);
        cipher.init(Cipher.DECRYPT_MODE, key, iv);

        byte[] buf = new byte[BUFFER];
        long written = 0L;
        int read;
        while ((read = in.read(buf)) != -1) {
            byte[] part = cipher.update(buf, 0, read);
            if (part != null && part.length > 0) {
                out.write(part);
                written += part.length;
            }
        }
        byte[] last = cipher.doFinal();
        if (last != null && last.length > 0) {
            out.write(last);
            written += last.length;
        }
        out.flush();
        return written;
    }

    /** 작은 입력용(테스트·단문). 큰 파일은 {@link #decryptToFile} 을 쓴다. */
    public byte[] decrypt(byte[] cipherText) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance(transformation);
        cipher.init(Cipher.DECRYPT_MODE, key, iv);
        return cipher.doFinal(cipherText);
    }

    /** 같은 규약으로 암호화한다 — <b>테스트가 왕복을 확인하려고</b> 쓴다. 운영 경로는 복호화만 한다. */
    public byte[] encrypt(byte[] plain) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance(transformation);
        cipher.init(Cipher.ENCRYPT_MODE, key, iv);
        return cipher.doFinal(plain);
    }

    // ── 진단 ──────────────────────────────────────────────────────────────

    /** 로그·상태 표기용. <b>키 값은 담지 않는다</b> — 길이만 말한다. */
    public String describe() {
        return "%s (키 %d바이트/%d비트)".formatted(transformation, keyBytes, keyBytes * 8);
    }

    public String transformation() {
        return transformation;
    }

    private static boolean isAesKeyLength(int len) {
        for (int ok : AES_KEY_BYTES) {
            if (ok == len) {
                return true;
            }
        }
        return false;
    }

    private static String required(Map<String, String> p, String name, Path file) {
        String v = p.get(name);
        if (v == null || v.isEmpty()) {
            throw new IllegalStateException("복호화 키 파일에 '%s' 가 없습니다 — %s".formatted(name, file));
        }
        return v;
    }
}
