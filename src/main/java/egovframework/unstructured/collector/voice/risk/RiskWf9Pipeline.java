package egovframework.unstructured.collector.voice.risk;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import egovframework.unstructured.collector.common.logging.LogCollectorClient;
import lombok.extern.log4j.Log4j2;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.Map;

/** WF9 작업 한 건 — ① 가린 문서 읽기 → ② 입력 규격 검사 → ③ 제논 WF9(Code Serving) → ④ 파싱 · 행 변환 → ⑤ 로그 컬렉터 통째 교체. */
@Log4j2
@Component
public class RiskWf9Pipeline {

    /** 한 건의 결과 — 집계만. */
    public record Outcome(
            int findings,
            int reviews,
            int inserted,
            int skipped,
            long elapsedMs,
            boolean purgeMarked   // T1 폐기 완료를 적었는지(제논 실호출 정상 응답 뒤 · 로그 컬렉터가 받았을 때)
    ) {}

    private final GenonPortalClient portal;
    private final LogCollectorClient logCollector;
    private final RiskWf9Properties props;
    private final ObjectMapper om;
    /** 전처리 원문서(processed.json)를 가리는 커넥터 speech-results — 없으면 그 작업은 다시 할 수 없는 실패다. */
    private final SpeechResultsDeidClient deid;

    public RiskWf9Pipeline(GenonPortalClient portal, LogCollectorClient logCollector, RiskWf9Properties props,
                           ObjectMapper objectMapper) {
        this(portal, logCollector, props, objectMapper, null);
    }

    @Autowired
    public RiskWf9Pipeline(GenonPortalClient portal, LogCollectorClient logCollector, RiskWf9Properties props,
                           ObjectMapper objectMapper, SpeechResultsDeidClient deid) {
        this.deid = deid;
        this.portal = portal;
        this.logCollector = logCollector;
        this.props = props;
        this.om = objectMapper;
    }

    /** 끝까지 갈 수 없는 까닭 — 갈 수 있으면 null. 막혀 있으면 스풀에 넣지 않고 작업자도 돌지 않는다(재시도를 태우지 않게). */
    public String blocker() {
        if (!logCollector.isEnabled()) {
            return "로그 컬렉터 미연동(log-collector.enabled · base-url)";
        }
        return portal.blocker();
    }

    /** @throws Wf9Failure 단계 · 다시 할지 */
    public Outcome run(
            Wf9Job job,
            Path doc     // 스풀의 가린 WF9 입력 문서({@link Wf9Spool#DOC_FILE})
    ) {
        long t0 = System.currentTimeMillis();

        // ① 가린 문서 — 배치가 비식별(마스킹)을 마친 전사로 만들었다. 못 읽으면 다시 해도 같다
        JsonNode document;
        try {
            document = om.readTree(Files.readAllBytes(doc));
        } catch (Exception e) {
            throw Wf9Failure.permanent(Wf9Failure.Stage.INPUT, "가린 문서를 읽지 못함 — " + e.getClass().getSimpleName());
        }
        // ①-2 온프레미스 전처리 원문서면 커넥터가 구조 그대로 가린다(잔존 개인정보 422 · 형식 400 은 포기 — 외부망으로 보내지 않는다)
        if (Wf9Spool.PROCESSED_FILE.equals(doc.getFileName().toString())) {
            if (deid == null) {
                throw Wf9Failure.permanent(Wf9Failure.Stage.DEID, "전처리 원문서를 가릴 커넥터 클라이언트가 없다");
            }
            JsonNode masked = deid.deidentify(job.recFileId(), job.execId(), document);
            int restored = Wf9ProcessedDocument.restoreCodes(document, masked);
            if (restored > 0) {
                log.debug("[WF9] {} — 가린 문서 코드 칸 {}개 되돌림(화자 · 상태 · 사건)", job.shortId(), restored);
            }
            document = masked;
        }

        // ② 입력 규격 검사 — 위반이면 외부망으로 보내지 않고 포기 · 빠진 값은 가이드 v4 6 · 7장 기본값으로 채운다(경로 · 필드 이름만 로그)
        Wf9InputGuard.Report guard = Wf9InputGuard.check(document);
        if (!guard.filled().isEmpty()) {
            log.info("[WF9] {} — 입력 빈 값 채움 {}", job.shortId(), guard.filled());
        }
        if (!guard.warnings().isEmpty()) {
            log.warn("[WF9] {} — 입력 경고 {}(보내기는 한다)", job.shortId(), guard.warnings());
        }

        // ③ 제논 WF9(Code Serving)
        String message;
        try {
            message = om.writeValueAsString(document);
        } catch (Exception e) {
            throw Wf9Failure.permanent(Wf9Failure.Stage.PORTAL, "가린 문서를 글로 바꾸지 못함 — " + e.getClass().getSimpleName());
        }
        String answer = portal.wf9(message);   // HTTP 200 + SSE end 일 때만 돌아온다(그 밖은 Wf9Failure)
        boolean purged = props.portalMode() == RiskWf9Properties.PortalMode.REST
                && markPurged(job, "WF9");   // 가린 문서도 제논에 남지 않는다 — 폐기 일시를 이 응답 시각으로

        // ④ {findings, reviews} → 행.
        Wf9Signals.Parsed parsed = Wf9Signals.parse(om, answer);
        Wf9Signals.Rows rows = Wf9Signals.toRows(parsed, Map.of(), props.contentFields(), props.riskClassFields());
        if (rows.offSpec() > 0) {
            // 항목 규격(2026-11-20 제논 실응답 기준 — content · risk_type)과 다른 답. 값은 싣지 않고 필드 이름만 — 응답 모양이 바뀌면 설정으로 맞춘다
            log.warn("[WF9] {} — 항목 규격 밖 {}개(약속한 내용 필드 '{}' 없음) · 받은 필드 {} · 맞추려면 voice.risk-wf9.content-fields · risk-class-fields",
                    job.shortId(), rows.offSpec(), props.contentFields().isEmpty() ? "-" : props.contentFields().get(0),
                    rows.offSpecFields());
        }

        // ⑤ 로그 컬렉터 — 녹음 단위 통째 교체(0건이면 지우기만)
        int inserted;
        try {
            inserted = logCollector.replaceContactRiskSignals(job.recFileId(), new LogCollectorClient.ContactRiskReplaceReq(
                    job.corrNo(), job.contactSeCd(), job.occurredLocal(), job.execId(), null, rows.signals()));
        } catch (LogCollectorClient.RejectedException e) {
            throw Wf9Failure.permanent(Wf9Failure.Stage.STORE, e.getMessage());
        } catch (LogCollectorClient.UnavailableException e) {
            throw Wf9Failure.retry(Wf9Failure.Stage.STORE, e.getMessage());
        }
        return new Outcome(parsed.findings().size(), parsed.reviews().size(), inserted, rows.skipped(),
                System.currentTimeMillis() - t0, purged);
    }

    /** T1 폐기 완료 — 제논 비저장 엔드포인트가 정상 응답한 직후(폐기 신호를 기다리지 않는다 · PL 합의 2026-11-20). */
    private boolean markPurged(Wf9Job job, String what) {
        boolean ok = logCollector.updatePurge(job.execId(), LogCollectorClient.PURGE_SUCCESS,
                LocalDateTime.now(Wf9Job.KST).withNano(0));
        if (!ok) {
            log.warn("[WF9] {} — 제논 {} 정상 응답 뒤 T1 폐기 완료를 적지 못함(배치 {}) · 작업은 계속",
                    job.shortId(), what, StringUtils.hasText(job.execId()) ? job.execId() : "없음");
        }
        return ok;
    }
}
