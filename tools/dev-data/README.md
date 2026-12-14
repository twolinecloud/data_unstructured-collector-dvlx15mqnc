# 개발계 보라미 데이터 보정 — 수용자 사진 공통파일 누락 (2026-10-05)

## 무엇이 문제였나

개발계 보라미의 수용자 사진(`ir.tb_irim_bsif_ds`, 실제 · 마스킹 데이터)이 가리키는 **공통파일ID 8개**가
공통파일 표(`sm.tb_smsm_cmfi_bs`)에 없었다. 사진 1,661행 · 수용자 979명이 이 8개 키를 함께 쓰고 있어,
실제 이미지 배치가 매번 **979명 중 972명**을 `공통파일기본(TB_SMSM_CMFI_BS)에 CMMN_FILE_ID=… 가 없다` 로 수집(COLLECT) 실패했다.

`sm.tb_smsm_cmfi_bs` 는 개발계에 실 테이블이 없어 **수집기가 만든 참조 표(REF_DEV)**다
(`src/main/resources/sql/common_file_ref_table_postgres.sql`). 정형 수집기는 이 표를 읽지 않는다.

## 파일

| 파일 | 하는 일 |
|---|---|
| `borami_image_cmfi_missing.sql` | 조회만 — 요약 · 수집 대상(수용자별 최신 사진) 누락 수 · 누락 키 목록(키별 사진 행 · 수용자 수) |
| `borami_image_cmfi_fix.sql` | 보정 — 누락 키마다 공통파일 1행(DOC_ID `UNSFIX`+md5 14자리 · 암호화 Y · 생성자 `unsfix`). 끝에 확인 쿼리. **멱등** |
| `borami_image_cmfi_rollback.sql` | 되돌리기 — `crt_usr_id='unsfix'` 행만 지운다 |

사진 파일은 사진 동기화 폴더에서 DOC_ID 이름(기본 `{DOC_ID}.*`)으로 찾는다 — 보정 행(`UNSFIX…`)에 맞는 파일은
개발계 사진 동기화 폴더에 따로 넣어야 받는다.

> 2026-10-05 적용 당시에는 키마다 XVARM FILEKEY 1행(`xvarm.asyscontentelement`)도 넣어 개발계 PV 의 대시보드 더미 사진을 가리키게 했고,
> 당시 수집기의 브로커가 그 파일을 복사해 받았다. 2026-12-04 XVARM 제거로 FILEKEY · 브로커 부분은 지웠다(아래 결과 표는 그때 기록이다).

## 적용 (개발계 borami-db — 비밀번호는 파드 환경 변수, 출력 안 함)

```bash
kubectl -n data-pipeline exec -i borami-db-gijoxearrw-0 -- sh -c 'PGPASSWORD="$POSTGRES_PASSWORD" psql -h 127.0.0.1 -U "$POSTGRES_USER" -d "$POSTGRES_DB" -P pager=off -f -' < tools/dev-data/borami_image_cmfi_missing.sql
kubectl -n data-pipeline exec -i borami-db-gijoxearrw-0 -- sh -c 'PGPASSWORD="$POSTGRES_PASSWORD" psql -h 127.0.0.1 -U "$POSTGRES_USER" -d "$POSTGRES_DB" -P pager=off -v ON_ERROR_STOP=1 -1 -f -' < tools/dev-data/borami_image_cmfi_fix.sql
```

## 결과 (2026-10-05 16:1x 적용)

| 확인 | 적용 전 | 적용 후 |
|---|---|---|
| 누락 공통파일ID | 8개(사진 1,647행) | 0 — 공통파일 8행 · FILEKEY 8행 추가 |
| 수집 대상 979명 중 공통파일 누락 | 972 | **0**(972명이 보정 키 사용) |
| 실제 이미지 배치 | `20261005UNS002` 대상 979 · 성공 6 · **실패 973** | `20261005UNS008` 대상 979 · **성공 972 · 실패 0** · 건너뜀 7(이미 매핑) · Admin 매핑 신규 972 · T1 SUCCESS · T2 3단계 SUCCESS · T4 972 SUCCESS(SEND) |
