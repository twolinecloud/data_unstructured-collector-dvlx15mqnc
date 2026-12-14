-- ════════════════════════════════════════════════════════════════════════════
--  개발계 보라미 — 수용자 사진의 공통파일 누락 보정 (INSERT)            2026-10-05
-- ════════════════════════════════════════════════════════════════════════════
--  왜: 개발계 ir.tb_irim_bsif_ds 의 실제(마스킹) 사진 행이 가리키는 공통파일ID 가 sm.tb_smsm_cmfi_bs 에 없어
--      실제 이미지 배치가 '공통파일기본(TB_SMSM_CMFI_BS)에 CMMN_FILE_ID=… 가 없다' 로 COLLECT 실패한다(10-05 UNS002: 979 중 973).
--      sm.tb_smsm_cmfi_bs 는 개발계에 실 테이블이 없어 수집기가 REF_DEV 로 만든 참조 표다.
--  무엇: 누락 공통파일ID 마다 sm.tb_smsm_cmfi_bs 1행 — DOC_ID 'UNSFIX' + md5 14자리 · 암호화 'Y'(실 보라미처럼) · 생성자 'unsfix'(보정 표식)
--  파일: 사진 동기화 폴더에서 DOC_ID 이름으로 찾는다 — 보정 행에 맞는 파일은 개발계 사진 동기화 폴더에 따로 넣어야 받는다.
--        (2026-10-05 판은 XVARM FILEKEY 행도 넣었다 — 2026-12-04 XVARM 제거로 그 부분을 지웠다)
--  멱등: 이미 있는 키는 건너뛴다(몇 번 돌려도 같다). 되돌리기: borami_image_cmfi_rollback.sql
--  적용: kubectl -n data-pipeline exec -i borami-db-gijoxearrw-0 -- sh -c \
--          'PGPASSWORD="$POSTGRES_PASSWORD" psql -h 127.0.0.1 -U "$POSTGRES_USER" -d "$POSTGRES_DB" -v ON_ERROR_STOP=1 -1 -f -' < 이 파일
-- ════════════════════════════════════════════════════════════════════════════

INSERT INTO sm.tb_smsm_cmfi_bs
       (cmmn_file_id, doc_id, file_nm, corr_wrk_se_cd, file_ty_cd, reg_dt, rprs_yn, cmmn_file_enc_yn, del_yn,
        crt_dt, crt_usr_id, mdfcn_dt, mdfcn_usr_id)
SELECT m.id,
       'UNSFIX' || substr(md5(m.id), 1, 14),
       'devfix_' || m.id || '.jpg',
       '01', 'A', CURRENT_TIMESTAMP, 'Y', 'Y', 'N',
       CURRENT_TIMESTAMP, 'unsfix', CURRENT_TIMESTAMP, 'unsfix'
  FROM (SELECT DISTINCT b.image_cmmn_file_id AS id
          FROM ir.tb_irim_bsif_ds b
          LEFT JOIN sm.tb_smsm_cmfi_bs c ON c.cmmn_file_id = b.image_cmmn_file_id
         WHERE b.image_se_cd = '1'
           AND b.corr_no NOT LIKE 'SIMIMG%'
           AND b.image_cmmn_file_id IS NOT NULL
           AND c.cmmn_file_id IS NULL) m;

-- 확인 — 수집 대상(수용자별 최신 사진) 중 공통파일 누락 0 이어야 한다
SELECT COUNT(*)                                       AS latest_rows,
       COUNT(*) FILTER (WHERE c.cmmn_file_id IS NULL) AS latest_missing_cmfi,
       COUNT(*) FILTER (WHERE c.crt_usr_id = 'unsfix') AS latest_via_fix
  FROM (SELECT b.*, ROW_NUMBER() OVER (PARTITION BY b.corr_no ORDER BY b.image_sn DESC) rn
          FROM ir.tb_irim_bsif_ds b
         WHERE b.image_se_cd = '1' AND b.corr_no NOT LIKE 'SIMIMG%') t
  LEFT JOIN sm.tb_smsm_cmfi_bs c ON c.cmmn_file_id = t.image_cmmn_file_id
 WHERE t.rn = 1;

SELECT c.cmmn_file_id, c.doc_id, c.cmmn_file_enc_yn
  FROM sm.tb_smsm_cmfi_bs c
 WHERE c.crt_usr_id = 'unsfix'
 ORDER BY c.cmmn_file_id;
