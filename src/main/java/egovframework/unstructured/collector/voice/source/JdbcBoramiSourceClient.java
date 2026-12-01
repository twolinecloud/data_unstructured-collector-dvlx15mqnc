package egovframework.unstructured.collector.voice.source;

import egovframework.unstructured.collector.common.config.BoramiTableNames;
import egovframework.unstructured.collector.common.config.VoiceProperties;
import egovframework.unstructured.collector.voice.mapper.BoramiVoiceMapper;
import egovframework.unstructured.collector.common.model.BatchWindow;
import egovframework.unstructured.collector.common.model.VoiceTarget;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.stereotype.Component;

import java.util.List;

/** DB 직결 조회 — 로컬 Mock 보라미(H2) · 개발계 {@code borami-db} · 운영 보라미 DB 프록시(11-16 회의 · 풀 없이 동시 2)를 본다. */
@Log4j2
@Component
@RequiredArgsConstructor
public class JdbcBoramiSourceClient implements BoramiSourceClient {

    private final BoramiVoiceMapper mapper;
    private final BoramiTableNames tables;
    private final VoiceProperties props;
    private final egovframework.unstructured.collector.common.config.SourceTestFilter testFilter;

    @Override
    public List<VoiceTarget> findMeetTargets(BatchWindow window, List<String> speclCodes, int limit) {
        return findMeetTargets(window, speclCodes, limit, 0);
    }

    @Override
    public List<VoiceTarget> findMeetTargets(BatchWindow window, List<String> speclCodes, int limit, int offset) {
        if (props.batch().adncSeCd() == null || props.batch().adncSeCd().isEmpty()) {
            throw new IllegalStateException("접견구분 코드(voice.batch.adnc-se-cd · VOICE_ADNC_CODES)가 비어 있다 — 변호인 접견까지 수집하지 않게 조회를 멈춘다");
        }
        try {
            List<VoiceTarget> rows = mapper.selectMeetTargets(params(window, speclCodes, limit, offset));
            log.info("[Source:JDBC] 접견 대상 {}건 (window={}{})", rows.size(), window,
                    offset > 0 ? ", offset=" + offset : "");
            return rows;
        } catch (Exception e) {
            throw explain("접견", e);
        }
    }

    @Override
    public List<VoiceTarget> findPhoneTargets(BatchWindow window, List<String> speclCodes, int limit) {
        return findPhoneTargets(window, speclCodes, limit, 0);
    }

    @Override
    public List<VoiceTarget> findPhoneTargets(BatchWindow window, List<String> speclCodes, int limit, int offset) {
        try {
            List<VoiceTarget> rows = mapper.selectPhoneTargets(params(window, speclCodes, limit, offset));
            log.info("[Source:JDBC] 전화 대상 {}건 (window={}{})", rows.size(), window,
                    offset > 0 ? ", offset=" + offset : "");
            return rows;
        } catch (Exception e) {
            throw explain("전화", e);
        }
    }

    /** SQL 오류에 지금 어떤 테이블을 보고 있는지를 붙여 다시 던진다. */
    private IllegalStateException explain(String what, Exception e) {
        String msg = """
                %s 조회 실패 — 스키마·테이블 설정이 실제 DB 와 맞는지 확인할 것.
                  현재 대상: %s
                  설정 키  : voice.source.schema.{imsc,rerd,smsm,irim} · voice.source.direct-db.url
                  참고     : 개발계는 공통파일기본을 xvarm-mock 스키마에 만든다(MOCK_DEV) · 운영은 REAL(실 sm 스키마)
                  원인     : %s"""
                .formatted(what, tables.describe(), rootMessage(e));
        log.error("[Source:JDBC] {}", msg);
        return new IllegalStateException(msg, e);
    }

    private String rootMessage(Throwable t) {
        Throwable cur = t;
        while (cur.getCause() != null && cur.getCause() != cur) {
            cur = cur.getCause();
        }
        String m = cur.getMessage();
        return m == null ? cur.getClass().getSimpleName() : m.replaceAll("\\s+", " ").trim();
    }

    /** 지름길 방식({@code TELP_PTCR_PRSR_YN})의 건수. */
    public int countByFlagShortcut(BatchWindow window, int limit) {
        return mapper.selectPhoneTargetsByFlag(
                params(window, props.batch().speclMngSeCd(), limit, 0)).size();
    }

    /** 특이수용자 테이블에 실제로 접근되는지 확인한다(진단). */
    public int probe() {
        BatchWindow now = BatchWindow.manual(
                java.time.LocalDateTime.now(), java.time.LocalDateTime.now());
        Integer n = mapper.probeImsc(params(now, props.batch().speclMngSeCd(), 1, 0));
        return n == null ? -1 : n;
    }

    /** 현재 조립된 테이블명(진단 표기용). */
    public String tableNames() {
        return tables.describe();
    }

    private BoramiQueryParams params(BatchWindow window, List<String> speclCodes, int limit, int offset) {
        VoiceProperties.Flag f = props.source().flag();
        return new BoramiQueryParams(
                tables.imscPtprDt(),
                tables.imphUcdrDs(),
                tables.rerdTfinDs(),
                tables.smsmCmfiBs(),
                tables.asysContentElement(),
                f.respondedYes(),
                f.ptcrYes(),
                f.notDeleted(),
                f.encrypted(),
                window.from(),
                window.to(),
                speclCodes,
                props.batch().adncSeCd(),
                limit,
                Math.max(0, offset),
                testFilter.insttCds(),
                testFilter.corrNos(),
                props.source().xvarmJoin() == VoiceProperties.XvarmJoin.TRACE);
    }

    @Override
    public String mode() {
        return "DIRECT_JDBC";
    }
}
