package egovframework.unstructured.collector.common.config;

import egovframework.unstructured.collector.common.config.VoiceProperties.CommonFileMode;
import egovframework.unstructured.collector.common.config.VoiceProperties.DecryptMode;
import egovframework.unstructured.collector.common.config.VoiceProperties.PhoneMode;
import egovframework.unstructured.collector.common.config.VoiceProperties.SourceMode;
import egovframework.unstructured.collector.common.config.VoiceProperties.SttMode;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/** 처리 구간 스위치의 런타임 상태. */
@Log4j2
@Component
@RequiredArgsConstructor
public class VoiceModeState {

    private final VoiceProperties props;

    private volatile SourceMode source;
    /** 전화 파일 연계 — 접견 · 사진(동기화 폴더)과 별개다. */
    private volatile PhoneMode phone;
    private volatile DecryptMode decrypt;
    private volatile SttMode stt;
    /** 공통파일기본 — 개발계 DB(DIRECT_JDBC)에서 이 표를 우리가 만든 것(MOCK_DEV)으로 볼지 실 표(REAL)로 볼지. */
    private volatile CommonFileMode commonFile;

    @PostConstruct
    void init() {
        this.source = props.source().mode();
        this.phone = props.phone().mode();
        this.decrypt = props.decrypt().mode();
        this.stt = props.stt().mode();
        this.commonFile = props.source().commonFileMode();
        log.info("[Mode] 초기 모드 — 접견트랙(source={} common-file={}) · 전화트랙(source={} phone={}) · 공통(decrypt={} stt={})",
                source, commonFile, source, phone, decrypt, stt);
    }

    public SourceMode source() {
        return source;
    }

    /** 전화 파일 연계 모드. */
    public PhoneMode phone() {
        return phone;
    }

    public DecryptMode decrypt() {
        return decrypt;
    }

    public SttMode stt() {
        return stt;
    }

    /** 공통파일기본 모드 — DIRECT_JDBC 에서만 의미가 있다. */
    public CommonFileMode commonFile() {
        return commonFile;
    }

    /** 현재 모드 전체(조회·화면 표시용). */
    public Map<String, String> snapshot() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("source", source.name());
        m.put("phone", phone.name());
        m.put("decrypt", decrypt.name());
        m.put("stt", stt.name());
        m.put("commonFile", commonFile.name());
        return m;
    }

    /** 기동 시 설정값(되돌리기 기준). */
    public Map<String, String> configured() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("source", props.source().mode().name());
        m.put("phone", props.phone().mode().name());
        m.put("decrypt", props.decrypt().mode().name());
        m.put("stt", props.stt().mode().name());
        m.put("commonFile", props.source().commonFileMode().name());
        return m;
    }

    /** 스위치 하나를 바꾼다. */
    public String set(String name, String value) {
        String key = name == null ? "" : name.trim().toLowerCase();
        String val = value == null ? "" : value.trim().toUpperCase();
        String before;
        switch (key) {
            case "source" -> {
                before = source.name();
                source = parse(SourceMode.class, val, key);
            }
            case "phone" -> {
                before = phone.name();
                phone = parse(PhoneMode.class, val, key);
            }
            case "decrypt" -> {
                before = decrypt.name();
                decrypt = parse(DecryptMode.class, val, key);
            }
            case "stt" -> {
                before = stt.name();
                stt = parse(SttMode.class, val, key);
            }
            case "commonfile" -> {
                before = commonFile.name();
                commonFile = parse(CommonFileMode.class, val, key);
            }
            default -> throw new IllegalArgumentException(
                    "알 수 없는 스위치: " + name + " (source/phone/decrypt/stt/commonFile 중 하나여야 한다)");
        }
        log.info("[Mode] {} 변경 — {} → {}", key, before, val);
        return before;
    }

    /** 기동 시 설정값으로 되돌린다. */
    public void resetToConfigured() {
        init();
    }

    private <E extends Enum<E>> E parse(Class<E> type, String value, String key) {
        try {
            return Enum.valueOf(type, value);
        } catch (IllegalArgumentException e) {
            StringBuilder allowed = new StringBuilder();
            for (E c : type.getEnumConstants()) {
                allowed.append(allowed.isEmpty() ? "" : ", ").append(c.name());
            }
            throw new IllegalArgumentException(
                    "%s 에 쓸 수 없는 값: %s (허용: %s)".formatted(key, value, allowed));
        }
    }
}
