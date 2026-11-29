package egovframework.unstructured.collector.common.sync;

import egovframework.unstructured.collector.common.model.VoiceTarget;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.ThreadLocalRandom;

/** ESB 가 떨궈 준 파일의 이름을 어떻게 알아볼 것인가. */
@Component
public class EsbFileNamingPolicy {

    public enum Policy {
        /** 업무 파일명 그대로 — 대상과 1:1 매핑이 성립한다. */
        ORIGINAL,
        /** 표준 A 의 .DAT 규약 — 업무 키가 없어 별도 매핑 수단이 필요하다. */
        ESB_DAT
    }

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyyMMddHHmmssSSS");

    /** 대상에 대응하는 수신 파일명을 만든다(Mock 생성·탐색 양쪽에서 같은 규칙을 쓴다). */
    public String expectedFileName(VoiceTarget target, Policy policy) {
        if (policy == Policy.ESB_DAT) {
            return datName(target, "BOR", "KAI", LocalDateTime.now());
        }
        return target.srcFileName();
    }

    /** 표준 A 의 {@code .DAT} 파일명을 만든다. */
    public String datName(VoiceTarget target, String sndDomain, String rcvDomain, LocalDateTime at) {
        int rand = ThreadLocalRandom.current().nextInt(0, 100_000);
        return "R_%s_%s_%s_%s%05d.DAT".formatted(
                ifId(target), sndDomain, rcvDomain, TS.format(at), rand);
    }

    /** 인터페이스ID 5자리 자리표시자 — 실제 값은 미확정(Q2). */
    private String ifId(VoiceTarget target) {
        return switch (target.kind()) {
            case MEET -> "IF001";
            case PHONE -> "IF002";
        };
    }
}
