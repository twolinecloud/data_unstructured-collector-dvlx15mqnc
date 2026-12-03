package egovframework.unstructured.collector.voice.stt;

import com.fasterxml.jackson.databind.JsonNode;
import egovframework.unstructured.collector.common.model.SttResult;
import egovframework.unstructured.collector.common.model.VoiceFile;
import egovframework.unstructured.collector.common.model.VoiceKind;
import egovframework.unstructured.collector.common.model.VoiceTarget;
import egovframework.unstructured.collector.voice.stt.genon.GenonCall;
import egovframework.unstructured.collector.voice.stt.genon.GenonSttClient;
import lombok.extern.log4j.Log4j2;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.UUID;

/** 온프레미스 전처리 STT — {@code POST /audio/process} 한 번으로 전사(PPP 전송용)와 WF9 입력 원문서(낱말 시각 · 운율 · 음향)를 함께 받는다. */
@Log4j2
@Component
public class ProcessSttClient implements SttClient {

    static final String MODE = "PROCESS";
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    /** 전처리 한 건 — 원문서는 가리기 전이다(디스크엔 WF9 스풀에만 · 커넥터 speech-results 로 가린 뒤 제논에 보낸다). */
    public record Processed(
            SttResult stt,       // 전사 — 배치 DEIDENT · SEND 가 쓴다
            JsonNode document,   // audio/process 응답 그대로 {function, input{contact_records, speech_results}}
            String contactId     // 호출에 실은 무작위 대체 ID — WF9 작업의 contact_id
    ) {

        /** 원문서를 싣지 않는다. */
        @Override
        public String toString() {
            return "Processed[" + contactId + " · " + stt.charCount() + "자]";
        }
    }

    private final GenonSttClient genon;

    public ProcessSttClient(GenonSttClient genon) {
        this.genon = genon;
    }

    /** 접견 · 전화 한 건을 전처리한다 — 실제 녹음 키는 보내지 않고 무작위 contact_id 를 싣는다. */
    public Processed process(VoiceFile file) {
        VoiceTarget t = file.target();
        String contactId = "C-" + UUID.randomUUID().toString().replace("-", "");
        String contactType = t != null && t.kind() == VoiceKind.PHONE ? "전화" : "접견";
        LocalDateTime at = t == null || t.occurredAt() == null ? LocalDateTime.now(KST) : t.occurredAt();
        Instant occurredAt = at.atZone(KST).toInstant();
        GenonCall call = genon.processContactAudio(file.path().toFile(), null, null, contactId, contactType, occurredAt);
        SttResult r = GenonSttClient.toSttResult(call);
        String engine = "MOCK".equals(call.mode()) ? MODE + "(MOCK)" : MODE;
        SttResult stt = new SttResult(r.text(), engine, r.duration(), false, r.language(), r.segments());
        log.info("[STT:PROCESS] {} — {}자 · {}초 · 구간 {}개 · {}ms{}", file.path().getFileName(), stt.charCount(),
                stt.duration(), stt.segments().size(), call.elapsedMs(), "MOCK".equals(call.mode()) ? " (MOCK)" : "");
        return new Processed(stt, call.body(), contactId);
    }

    /** 전사만 — 원문서는 버린다(WF9 원문서가 필요하면 {@link #process}). */
    @Override
    public SttResult transcribe(VoiceFile file) {
        return process(file).stt();
    }

    @Override
    public String mode() {
        return MODE;
    }

    /** 실제로 부르지 않는(제논 모양 MOCK) 상태인가. */
    public boolean callsMock() {
        return genon.callMode() == egovframework.unstructured.collector.voice.stt.genon.GenonSttProperties.Mode.MOCK;
    }
}
