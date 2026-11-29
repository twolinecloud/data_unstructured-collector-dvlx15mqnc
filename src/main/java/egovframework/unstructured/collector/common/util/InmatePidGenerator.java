package egovframework.unstructured.collector.common.util;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** 로그·연동에 쓸 비식별 수용자 ID(INMATE_PID) 를 만든다. */
@Component
public class InmatePidGenerator {

    /** 해시 salt — 환경마다 고정해야 같은 사람이 같은 PID 를 유지한다 — ⚠ 옛 서비스명 기본값이지만 이관 뒤에도 바꾸지 않는다. */
    @Value("${voice.inmate-pid.salt:kcais-voice-collector}")
    private String salt;

    /** 접두어 — 로그에서 이 값이 PID 임을 알아보기 위한 표식. */
    @Value("${voice.inmate-pid.prefix:VP}")
    private String prefix;

    /** 교정번호로부터 PID 를 만든다. */
    public String of(String corrNo) {
        if (corrNo == null || corrNo.isBlank()) {
            return prefix + "UNKNOWN";
        }
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest((salt + "|" + corrNo).getBytes(StandardCharsets.UTF_8));
            // 16 hex = 64bit. 수용자 수 규모에서 충돌 확률은 무시할 수 있다.
            return prefix + HexFormat.of().formatHex(digest, 0, 8);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 을 쓸 수 없다", e);
        }
    }
}
