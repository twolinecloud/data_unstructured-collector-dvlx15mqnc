-- ════════════════════════════════════════════════════════════════════════════
--  공통파일기본 MOCK (개발계) — 개발계 borami-db(PostgreSQL)에 없는 공통파일기본 표를 만든다
-- ════════════════════════════════════════════════════════════════════════════
--  SimulationDataService.ensureCommonFileMockTable() 가 실행한다(voice.source.common-file-mode=MOCK_DEV 이고 DB 가 PostgreSQL 일 때).
--  __SM__ 은 voice.source.common-file-mock.schema (기본 sm) 로 치환된다.
--  사람이 DBeaver 에서 돌리는 판은 ref/borami_missing_tables.sql — 이 파일과 DDL 을 같게 유지할 것.
--  XVARM(ASYSCONTENTELEMENT) 모의 표는 2026-12-04 지웠다 — 파일은 보라미 동기화 폴더에서 DOC_ID 로 찾는다.
--
--  컬럼 정의 근거: ref/c9uviulsfMXZ-비정형-140926-020258.pdf (테이블 정의서) — TB_SMSM_CMFI_BS 17컬럼 전체.
--  ⚠ 문장은 세미콜론으로 나눈다. 문자열 안에 세미콜론을 쓰지 말 것.
-- ════════════════════════════════════════════════════════════════════════════

CREATE SCHEMA IF NOT EXISTS __SM__;

CREATE TABLE IF NOT EXISTS __SM__.tb_smsm_cmfi_bs (
    cmmn_file_id        VARCHAR(20)   NOT NULL,   -- 공통파일ID (= TB_RERD_TFIN_DS.TBLT_RECRD_FILE_ID)
    doc_id              VARCHAR(20)   NOT NULL,   -- 문서ID — 동기화 폴더에서 파일을 찾는 키
    file_nm             VARCHAR(500),             -- 파일명
    corr_wrk_se_cd      VARCHAR(2),               -- 교정업무구분코드
    file_ty_cd          VARCHAR(1),               -- 파일유형코드
    file_dcf_cd         VARCHAR(7),               -- 파일상세분류코드
    wrk_idfc_vl         VARCHAR(100),             -- 업무식별값
    reg_dt              TIMESTAMP,                -- 등록일시
    sort_sq             NUMERIC(20,0),            -- 정렬순서
    rprs_yn             CHAR(1),                  -- 대표여부
    cmmn_file_enc_yn    CHAR(1),                  -- 공통파일암호화여부 — 'N' 인 파일을 복호화하면 원본이 깨진다
    del_yn              CHAR(1),                  -- 삭제여부
    atrz_file_use_yn    CHAR(1),                  -- 결재파일사용여부
    crt_dt              TIMESTAMP     NOT NULL,   -- 생성일시
    crt_usr_id          VARCHAR(40)   NOT NULL,   -- 생성사용자ID
    mdfcn_dt            TIMESTAMP     NOT NULL,   -- 수정일시
    mdfcn_usr_id        VARCHAR(40)   NOT NULL,   -- 수정사용자ID
    CONSTRAINT pk_tb_smsm_cmfi_bs PRIMARY KEY (cmmn_file_id)
);

CREATE INDEX IF NOT EXISTS ix_smsm_cmfi_doc_id ON __SM__.tb_smsm_cmfi_bs (doc_id);
