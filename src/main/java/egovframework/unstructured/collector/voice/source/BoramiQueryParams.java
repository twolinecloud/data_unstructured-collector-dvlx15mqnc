package egovframework.unstructured.collector.voice.source;

import egovframework.unstructured.collector.common.config.BoramiTableNames;
import java.time.LocalDateTime;
import java.util.List;

/** 보라미 조회 SQL 에 넘기는 값 묶음. */
public record BoramiQueryParams(
        String tImsc,             // 특이수용자상세 테이블명 (스키마 포함 가능)
        String tImph,             // 사용자통화내역 — 특이수용자와 같은 {@code im} 스키마지만 테이블명이 다르다
        String tRerd,             // 녹취파일내역
        String tSmsm,             // 공통파일기본
        String tXvarm,            // XVARM 콘텐츠 메타
        String flagRespondedYes,  // {@code TELP_PCALL_RSPNS_YN} 의 '응답함' 값(수집쿼리 v5)
        String flagPtcrYes,       // {@code TELP_PTCR_PRSR_YN} 의 '특이수용자' 값
        String flagNotDeleted,    // {@code DEL_YN} 계열의 '삭제 안 됨' 값
        String flagEncrypted,     // {@code CMMN_FILE_ENC_YN} 의 '암호화됨' 값
        LocalDateTime from,       // 시간창 시작(포함)
        LocalDateTime to,         // 시간창 종료(미포함)
        List<String> speclCodes,  // 특별관리구분코드 목록
        List<String> adncCodes,   // 접견구분코드 목록(접견만 · 수집쿼리 v5)
        int limit,                // 상한
        int offset,               // 건너뛸 행 수
        List<String> insttCds,    // 운영 테스트 조건 — 교정기관코드(비면 거르지 않음 · {@code SourceTestFilter})
        List<String> corrNos,     // 운영 테스트 조건 — 교정번호(비면 거르지 않음)
        boolean xvarmJoin         // 접견 조회에 XVARM({@code tXvarm})을 조인해 FILEKEY 를 붙이나
) {
}
