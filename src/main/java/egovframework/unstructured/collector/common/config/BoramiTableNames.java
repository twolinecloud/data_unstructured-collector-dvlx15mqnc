package egovframework.unstructured.collector.common.config;

import egovframework.unstructured.collector.common.config.VoiceModeState;
import egovframework.unstructured.collector.common.config.VoiceProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.regex.Pattern;

/** 보라미 테이블의 정규화된 이름을 만든다 — 스키마가 있으면 {@code 스키마.테이블}, 없으면 그대로 — ⚠ 이 값은 MyBatis 의 {@code ${}} 로 들어간다 — 바인딩이 아니라 문자열 치환이라 SQL 에 그대로 박힌다. */
@Log4j2
@Component
@RequiredArgsConstructor
public class BoramiTableNames {

    /** SQL 식별자로 허용할 형식 — 영문으로 시작하고 영숫자·언더스코어만. */
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

    private final VoiceProperties props;
    private final VoiceModeState modeState;
    private final DbKindDetector db;

    /** 특이수용자상세 — 실제 {@code im.TB_IMSC_PTPR_DT} */
    public String imscPtprDt() {
        return qualify(realSchema(schema().imsc()), "TB_IMSC_PTPR_DT");
    }

    /** H2(로컬 Mock)는 항상 평평하다 — 설정 스키마(im/re/sm)는 개발계·운영 DB 에만 붙는다. */
    private String realSchema(String configured) {
        return db.isH2() ? "" : configured;
    }

    /** 녹취파일내역 — 실제 {@code re.TB_RERD_TFIN_DS} */
    public String rerdTfinDs() {
        return qualify(realSchema(schema().rerd()), "TB_RERD_TFIN_DS");
    }

    /** 공통파일기본 — 실제 {@code sm.TB_SMSM_CMFI_BS} (2026-09-12 기준 borami-db 에 없음) */
    public String smsmCmfiBs() {
        return qualify(smsmSchema(), "TB_SMSM_CMFI_BS");
    }

    /** 공통파일기본이 놓인 스키마 — MOCK_DEV 면 우리가 만든 곳, REAL 이면 설정값. H2 는 항상 평평. */
    public String smsmSchema() {
        if (db.isH2()) {
            return "";
        }
        return isXvarmMock() ? props.source().xvarmMock().schemaSmsm() : schema().smsm();
    }

    /** XVARM 테이블이 놓인 스키마 — 위와 같은 규칙. */
    public String xvarmSchema() {
        if (db.isH2()) {
            return "";
        }
        return isXvarmMock() ? props.source().xvarmMock().schemaXvarm() : schema().xvarm();
    }

    public boolean isXvarmMock() {
        return modeState.xvarm() == VoiceProperties.XvarmMode.MOCK_DEV;
    }

    /** 수용자 이미지 내역 — 실제 {@code ir.TB_IRIM_BSIF_DS}. 사진은 {@code IMAGE_SE_CD='1'} */
    public String irimBsifDs() {
        return qualify(realSchema(schema().irim()), "TB_IRIM_BSIF_DS");
    }

    /** 수용자기본 — 실제 {@code ir.TB_IRIM_PRBS_BS}(이미지 내역과 같은 {@code ir} 스키마). 이미지 수집은 수용상태만 읽는다. */
    public String irimPrbsBs() {
        return qualify(realSchema(schema().irim()), "TB_IRIM_PRBS_BS");
    }

    /** 사용자통화내역 — 특이수용자와 같은 {@code im} 스키마에 있다 */
    public String imphUcdrDs() {
        return qualify(realSchema(schema().imsc()), "TB_IMPH_UCDR_DS");
    }

    /** XVARM 콘텐츠 메타 — 실제 스키마 미확인 (borami-db 에 없음) */
    public String asysContentElement() {
        return qualify(xvarmSchema(), "ASYSCONTENTELEMENT");
    }

    private VoiceProperties.Schema schema() {
        return props.source().schema();
    }

    /** 스키마가 비어 있으면 테이블명만, 있으면 {@code 스키마.테이블} 로 만든다. */
    private String qualify(String schema, String table) {
        if (!StringUtils.hasText(schema)) {
            return table;
        }
        String s = schema.trim();
        if (!IDENTIFIER.matcher(s).matches()) {
            throw new IllegalStateException(
                    "스키마명이 SQL 식별자 형식이 아니다: '%s' (영문으로 시작하는 영숫자·언더스코어만 허용)"
                            .formatted(schema));
        }
        return s + "." + table;
    }

    /** 현재 조립된 테이블명 전체(진단·기동 로그용). */
    public String describe() {
        return "특이수용자=%s, 녹취=%s, 공통파일=%s, 통화내역=%s, XVARM=%s, 이미지=%s, 수용자기본=%s (xvarm=%s · %s)".formatted(
                imscPtprDt(), rerdTfinDs(), smsmCmfiBs(), imphUcdrDs(), asysContentElement(), irimBsifDs(), irimPrbsBs(),
                modeState.xvarm(), db.label());
    }
}
