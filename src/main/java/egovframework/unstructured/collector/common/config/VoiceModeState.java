package egovframework.unstructured.collector.common.config;

import egovframework.unstructured.collector.common.config.VoiceProperties.BrokerMode;
import egovframework.unstructured.collector.common.config.VoiceProperties.DecryptMode;
import egovframework.unstructured.collector.common.config.VoiceProperties.PhoneMode;
import egovframework.unstructured.collector.common.config.VoiceProperties.SourceMode;
import egovframework.unstructured.collector.common.config.VoiceProperties.SttMode;
import egovframework.unstructured.collector.common.config.VoiceProperties.XvarmMode;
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
    private final DeployEnvPreset env;

    private volatile SourceMode source;
    private volatile BrokerMode broker;
    /** 전화 파일 연계 — 접견의 브로커 스위치와 별개다. */
    private volatile PhoneMode phone;
    private volatile DecryptMode decrypt;
    private volatile SttMode stt;
    /** XVARM 연동 — 개발계 DB(DIRECT_JDBC)에서 접견 4단 조인의 공통파일·XVARM 테이블을 어디서 볼지. */
    private volatile XvarmMode xvarm;

    /** XVARM 브로커 주소 — 모드가 아니라 주소지만 같은 곳에서 관리한다. */
    private volatile String brokerBaseUrl;

    @PostConstruct
    void init() {
        this.source = props.source().mode();
        this.broker = props.broker().mode();
        this.phone = props.phone().mode();
        this.decrypt = props.decrypt().mode();
        this.stt = props.stt().mode();
        this.xvarm = props.source().xvarmMode();
        // 설정(voice.broker.base-url)이 비면 환경 프리셋 — 로컬 localhost:8082 · K8s 브로커 서비스명
        this.brokerBaseUrl = nullToBlank(env.brokerBaseUrl());
        log.info("[Mode] 초기 모드 — 접견트랙(source={} xvarm={} broker={}) · 전화트랙(source={} phone={}) · 공통(decrypt={} stt={})",
                source, xvarm, broker, source, phone, decrypt, stt);
    }

    public SourceMode source() {
        return source;
    }

    public BrokerMode broker() {
        return broker;
    }

    /** 전화 파일 연계 모드. 브로커와 별개다. */
    public PhoneMode phone() {
        return phone;
    }

    public DecryptMode decrypt() {
        return decrypt;
    }

    public SttMode stt() {
        return stt;
    }

    /** XVARM 연동 모드 — DIRECT_JDBC 에서만 의미가 있다. */
    public XvarmMode xvarm() {
        return xvarm;
    }

    /** 현재 브로커 주소. 비어 있을 수 있다(REST 모드에서는 그 상태로 호출하면 실패한다). */
    public String brokerBaseUrl() {
        return brokerBaseUrl;
    }

    /** 브로커 주소를 바꾼다. 빈 값은 "주소 없음"으로 허용한다 — 일부러 지우고 실패를 재현해 볼 수 있어야 한다. */
    public String setBrokerBaseUrl(String value) {
        String v = (value == null) ? "" : value.trim();
        while (v.endsWith("/")) {
            v = v.substring(0, v.length() - 1);   // 뒤 슬래시는 경로를 붙일 때 이중이 된다
        }
        if (!v.isEmpty() && !(v.startsWith("http://") || v.startsWith("https://"))) {
            throw new IllegalArgumentException(
                    "브로커 주소는 http:// 또는 https:// 로 시작해야 한다: " + value);
        }
        String before = brokerBaseUrl;
        brokerBaseUrl = v;
        log.info("[Mode] 브로커 주소 변경 — {} → {}",
                before.isEmpty() ? "(없음)" : before, v.isEmpty() ? "(없음)" : v);
        return before;
    }

    private static String nullToBlank(String s) {
        return s == null ? "" : s.trim();
    }

    /** 현재 모드 전체(조회·화면 표시용). */
    public Map<String, String> snapshot() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("source", source.name());
        m.put("broker", broker.name());
        m.put("phone", phone.name());
        m.put("decrypt", decrypt.name());
        m.put("stt", stt.name());
        m.put("xvarm", xvarm.name());
        return m;
    }

    /** 기동 시 설정값(되돌리기 기준). */
    public Map<String, String> configured() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("source", props.source().mode().name());
        m.put("broker", props.broker().mode().name());
        m.put("phone", props.phone().mode().name());
        m.put("decrypt", props.decrypt().mode().name());
        m.put("stt", props.stt().mode().name());
        m.put("xvarm", props.source().xvarmMode().name());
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
            case "broker" -> {
                before = broker.name();
                broker = parse(BrokerMode.class, val, key);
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
            case "xvarm" -> {
                before = xvarm.name();
                xvarm = parse(XvarmMode.class, val, key);
            }
            default -> throw new IllegalArgumentException(
                    "알 수 없는 스위치: " + name + " (source/broker/phone/decrypt/stt/xvarm 중 하나여야 한다)");
        }
        log.info("[Mode] {} 변경 — {} → {}", key, before, val);
        return before;
    }

    /** 기동 시 설정값으로 되돌린다. */
    public void resetToConfigured() {
        init();
    }

    /** 기동 시 브로커 주소(되돌리기 기준) — 설정이 비면 환경 프리셋 값. */
    public String configuredBrokerBaseUrl() {
        return nullToBlank(env.brokerBaseUrl());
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
