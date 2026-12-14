# unstructured-collector — 비정형 데이터 수집 서비스

보라미의 **비정형 데이터**를 수집한다.

- **음성**(접견·전화) — 동기화 폴더(접견)와 파일 연계(전화)에서 파일을 확보해 복호화하고 **STT 텍스트**로 만든 뒤
  **에이전트 커넥터에서 비식별**(`/api/v1/pipeline/deident/voice` · 건 단위 마스킹)하고, 가린 전사를 **에이전트 커넥터 bypass API**
  (`/api/v1/learn/transfer`)로 보낸다 — `[수집 COLLECT] → [정제/분석 ANALYZE] → [비식별 DEIDENT] → [적재/전송 SEND]` 4단계.
  비식별에 실패한 건은 원문을 보내지 않는다(`VOICE_DEIDENT_ENABLED` 기본 `true`)
- **수용자 사진** — 보라미 배치가 동기화 폴더에 넣어 준 최신 사진을 확인(이미지 여부 · 필요하면 복호화)해 저장하고 Admin DB 에 경로를 매핑한다

정형 데이터는 `data-collector`, 파일 기반 비정형 데이터는 이 서비스가 맡는다.

> **이관 (2026-09-29)** — `data_voice-collector-x2daarjxe4`(voice-collector)에서 이 저장소로 옮기고 이름을 바꿨다.
> 투라코 서비스명 `unstructured-collector-dvlx15mqnc` · `spring.application.name=unstructured-collector`.
> 그대로 둔 것: 수용자 PID salt(`kcais-voice-collector` — 바꾸면 기존 T4·T5 이력과 PID 가 어긋난다) · 설정 접두 `voice.*`.
>
> 제논으로 가는 길은 늘 에이전트 커넥터를 거친다(2026-10-06 PL 확인). STT 결과는 PV 에 남기지 않는다.
> XVARM 브로커 연동은 2026-12-04 지웠다 — 접견 · 사진 원천 파일은 보라미 배치가 동기화 폴더에 넣어 준다.

---

## 1. 이 서비스가 하는 일 / 하지 않는 일

```
[수집 COLLECT]                [정제/분석 ANALYZE]      [비식별 DEIDENT]                 [적재/전송 SEND]
보라미 조회 → 동기화 폴더 대조 → 복호화 → 포맷 → STT  →  에이전트 커넥터 전사 마스킹   →  에이전트 커넥터 bypass API 로 청크 전송(gzip · chunked)
전화 파일 연계                                          (/api/v1/pipeline/deident/voice)    (file = 가린 전사 JSON · metadata = exec_id·inmate_no·type·file_name)
                                       │
                                       ▼
            log-collector : T1 · T2(COLLECT 1 · ANALYZE 2 · DEIDENT 3 · SEND 4) · T4 적재 (API)
```

- 결과는 PV 에 남기지 않는다. 비식별 · 에이전트 커넥터 전송이 실패하면 전사만 `{ROOT}/stt_temp/{execId}/` 에 보존했다가
  `resume=FROM_SEND` 재처리가 STT 없이 비식별부터 다시 해 보내고 지운다

| 하는 일 | 하지 않는 일 (다른 서비스 책임) |
|---|---|
| 대상 선별(특이수용자 필터) | 로그 테이블 INSERT → `log-collector` (API 로만 적재) |
| 동기화 폴더 대조 · 파일 수신 · 포맷 판별 | 재식별 매핑 → `data-collector` |
| 복호화 | STT 엔진 자체 → 온프레미스 전처리 · 제논 |
| STT 호출 · 원본 즉시 삭제 · **전사 비식별 요청**(실패 건은 원문 미전송) · **에이전트 커넥터 전송** · 처리 이력 적재(T2 COLLECT·ANALYZE·DEIDENT·SEND) | 비식별 엔진(마스킹) · 커넥터 → 제논 중계 · 그 뒤 적재·활용 → 에이전트 커넥터 · 제논 |

**R&R 은 2026-08-19 에 확정된 것이다.** 로그 테이블(T1~T11)의 단일 writer 는 로그 컬렉터다.
이 서비스도 자체 로그 테이블을 만들지 않는다.

---

## 2. 모드 스위치

외부 의존이 서로 다른 시점에 준비되어 각각 독립 스위치로 둔다. **실패해도 다른 모드로 빠지지 않는다**(Fail-fast).
시험용 가짜 구현은 `src/test` 에만 있다 — 운영 코드에는 MOCK 모드가 없다.

| 스위치 (환경변수) | 값 | 기본 |
|---|---|---|
| `voice.source.mode` (`VOICE_SOURCE_MODE`) | `DIRECT_JDBC`(보라미 DB 직접 · 운영은 DB 프록시) / `ESB_HTTP2DB` | `DIRECT_JDBC` |
| `voice.source.common-file-mode` (`VOICE_COMMON_FILE_MODE`) | `REF_DEV`(개발계 참조 표) / `REAL` | `REF_DEV` |
| `voice.phone.mode` (`VOICE_PHONE_MODE`) | `ESB` — 연계 스펙 확정 전에는 건마다 즉시 실패 | `ESB` |
| `voice.decrypt.mode` (`VOICE_DECRYPT_MODE`) | `SKIP` / `REAL` | `SKIP` |
| `voice.stt.mode` (`VOICE_STT_MODE`) | `PROCESS`(온프레미스 전처리) / `GENON` / `NPU` | `PROCESS` |
| `agent-connector.mode` (`AGENT_CONNECTOR_MODE`) | `REST` | `REST` |
| `genon.stt.mode` · `voice.risk-wf9.portal-mode` (`GENON_STT_MODE` · `GENON_WF9_MODE`) | `REST` | `REST` |

> 예전 값 `MOCK` · `MOCK_DEV` 를 넣으면 설정 바인딩에서 **기동이 실패한다**. 배포 설정에 남아 있지 않은지 먼저 본다.

공통파일기본 `REF_DEV` 는 개발계 borami-db 에 없는 `TB_SMSM_CMFI_BS` 를 `common-file-ref` 스키마에
만들어(`src/main/resources/sql/common_file_ref_table_postgres.sql`) 접견 조인이 돌게 한다. `REAL` 은 `voice.source.schema.smsm` 의 실 테이블을 조인한다.

---

## 3. 로컬 실행

```bash
mvn spring-boot:run
```

**프로파일을 안 주면 `local` 로 뜬다**(`spring.profiles.default: local`). K8s 이미지는 Dockerfile 이 프로파일을 박아 넣으므로 영향이 없다.
`local` 의 기본은 **포트 8085 · 보라미 조회 `DIRECT_JDBC`(개발계 borami-db 포트포워딩) · 전화 `ESB` · 복호화 `REAL` · STT `PROCESS`** 다.
로컬에는 보라미 배치가 없으므로 접견 · 사진 파일은 동기화 폴더(`dirs.receive-meet` · `receive-photo`)에 직접 넣는다.

```bash
kubectl port-forward -n data-pipeline svc/borami-db-gijoxearrw 15433:5432
BORAMI_DB_USER=borami BORAMI_DB_PASSWORD=... mvn spring-boot:run
```

### 로컬 포트 배치

| 포트 | 서비스 | 비고 |
|---:|---|---|
| 8080 | `agent-connector` | SEND 전송 대상(bypass API) — `AGENT_CONNECTOR_BASE_URL=http://localhost:8080` |
| **8085** | **`unstructured-collector`** | 이 서비스 |
| 8090 | `log-collector` | context-path **`/logc`** |

### 로그 컬렉터 연동 (로컬)

```yaml
log-collector:
  enabled: true
  base-url: http://localhost:8090/logc     # context-path 까지 포함해야 한다
```

- 컬렉터가 떠 있으면 **T1·T2·T4** 가 실제로 적재되고 EXEC_ID 도 컬렉터가 채번한다
- 떠 있지 않아도 이 서비스는 동작한다 — 호출 실패를 경고만 남기고, EXEC_ID 는 로컬 임시 ID(`…VOC-LOCAL`)로 대체된다

로그 컬렉터용 DB 는 별도다(네임스페이스가 다르니 `-n` 을 빠뜨리지 말 것).

| 대상 | 포트 | database | user | 용도 |
|---|---:|---|---|---|
| `admin-db` (service-core) | 15432 | `correction_ai` | `kcais` | 로그 컬렉터(`kcais` 스키마) · Admin DB |
| `borami-db` (data-pipeline) | 15433 | `borami` | `borami` | 보라미 조회 |

### 시험

```bash
mvn test                                         # 기본
SPRING_PROFILES_ACTIVE=prod mvn test -P prod     # 운영 프로필
```

시험은 H2 시험 DB(`BoramiTestDb` · `src/test/resources/schema-borami-test.sql` · `data-borami-test.sql`)와
테스트 픽스처(`TestConnectorServer` · `TestSttClient` · `TestPhoneFileProvider` · `TestDataSeeder` · `TestImageSeeder`)로 돈다.
시험 데이터 접두는 `FXT`, 시험 배치 실행 ID 의 작업코드는 `TST` 다.

---

## 4. API

| 경로 | 하는 일 |
|---|---|
| `POST /internal/schedule/refresh` · `/internal/batch/run` · `/internal/batch/reprocess` · `/internal/batch/cloud-send` · `GET /internal/batch/status` | 관리 화면(admin-api) 연동 — 스케줄 반영 · 바로 실행 · 긴급 재처리 · 클라우드 전송 · 상태 |
| `POST /internal/collect/unstructured-incremental` · `/internal/collect/reprocess` (+ `…/status`) | PL 규약 호환 진입점 |
| `GET /api/v1/voice/status` · `/health` · `/batches/pending` · `POST /batches/cancel` | 음성 구성 · 연계 헬스체크 · 미처리 건수 · 중단 |
| `POST /api/v1/image/batches` · `GET /progress` · `POST /cancel` · `GET /status` | 수용자 사진 수집 실행(동기) · 진행 · 중단 · 구성 |
| `GET /api/v1/image/photos/{corrNo}` · `/photos/{corrNo}/file` · `POST /photo-ref/sync` | 사진 매핑 조회 · 사진 파일 제공(챗봇) · `PHOTO_REF` 반영 |

개발 · 로컬이 아닌 프로필에서는 `TestApiBlockFilter` 가 시험 전용 경로와 시험 옵션을 404 로 막는다(인그레스 설정에 기대지 않는다).

---

## 5. 운영 동작

### 표준 디렉터리 — ROOT_DIR 아래

`base-dir`(ROOT_DIR) 을 비우면 OS · 프로필로 정한다: Windows `C:/k8s/unstructured_collector` · prod `/kcais/unstructured_collector` · 그 밖 Linux `/k8s/unstructured_collector`.
개발계 · 운영 차트는 `VOICE_BASE_DIR=/kcais/unstructured_collector` 를 준다.

```
{ROOT}/esb/meet      receive-meet   VOICE_MEET_DIR          보라미 동기화 접견 (ESB 수신)
{ROOT}/esb/phone     receive-phone  VOICE_PHONE_DIR         전화 파일 연계 수신
{ROOT}/esb/photo     receive-photo  VOICE_PHOTO_DIR         보라미 동기화 사진
{ROOT}/meet          sorted-meet    VOICE_MEET_SORTED_DIR   ESB 후처리 정리 (접견 · YYYYMMDD/)
{ROOT}/photo         sorted-photo   VOICE_PHOTO_SORTED_DIR  ESB 후처리 정리 (사진)
{ROOT}/decoding      work           VOICE_WORK_DIR          복호화 작업 · 멱등 표식
{ROOT}/stt_temp/{execId}                                    전송 실패 건의 전사 보존(FROM_SEND 재처리용 · 보낸 뒤 삭제)
```

동기화 폴더 규칙(이름 · 날짜 폴더 · 대조 · 삭제 시점 · 보관 일수 · 후처리 정리)은 `application.yml` 의 `voice.inbound.*` 주석이 기준이다.

### PII 원본 즉시 삭제

정책은 "복호화된 원본 음성은 STT 완료 즉시 삭제"다(계획서 5.3-(4)). 삭제는 `processOne` 의 **`finally`** 에서 한다 —
STT 가 실패하는 경로에서도 지워야 한다. `ResilienceE2ETest` 가 수신 · 작업 디렉터리를 세어 **전부 실패한 배치에서도 잔여 0** 임을 검증한다.

### T2 단계 로그 — COLLECT · ANALYZE · DEIDENT · SEND

로그 컬렉터의 비정형 체인은 `COLLECT 1 → ANALYZE 2 → DEIDENT 3 → SEND 4` 이다
(`POST /api/v1/logs/batches/{execId}/steps` → `PATCH /api/v1/logs/steps/{stepLogId}`).

| 단계 | 여는 시점 | 마감 시점 | in / out / err |
|---|---|---|---|
| `COLLECT` | 배치 시작 | 전 건 처리 후 | 대상(건너뜀 제외) / 파일 확보·복호화 성공 / 확보 실패 |
| `ANALYZE` | 첫 STT 직전 | **STT 처리가 끝난 직후** | 확보 성공 / STT 성공 / STT 실패 |
| `DEIDENT` | 첫 비식별 호출 직전 | 전 건 처리 후 | STT 성공 / 비식별 성공 / 비식별 실패(원문 미전송 · 전사 보존) |
| `SEND` | 첫 에이전트 커넥터 전송 직전 | 전송이 끝난 직후 | 비식별 성공 / 커넥터 수신 SUCCESS / 전송 실패(전사 보존) |

- `data-type-cd` 는 **`UNSTRUCTURED`**(C01 4종)
- 파일별 실패 단계는 `outcomes[].failedStep` 에 남는다. T1 마감에는 대표 오류 `[코드] 상세` 와 `ERR_TYPE_CD`(CONNECTION/TIMEOUT/DATA)가 실린다

### 재처리

실패한 건은 멱등 표식이 남지 않으므로 **다음 배치가 자동으로 다시 처리**한다.
긴급 재처리는 원배치와 같은 EXEC_ID 를 다시 여는 방식이다(`POST /internal/batch/reprocess`).

---

## 6. 실DB에서 확인된 차이 (2026-09-12)

`borami-db` 에 직접 붙어 확인한 결과, **문서만 보고 짠 SQL 로는 동작하지 않는** 지점들이 있었다. 전부 설정으로 흡수했다.

### ① 테이블이 스키마로 나뉘어 있다

```
im.tb_imsc_ptpr_dt    특이수용자상세
re.tb_rerd_tfin_ds    녹취파일내역
im.tb_imph_ucdr_ds    사용자통화내역
```

테이블명 접두어가 곧 스키마다. `voice.source.schema.{imsc,rerd,smsm,irim}` 로 주입하며, 비우면 수식 없이 나간다.

### ② 플래그 값 도메인이 문서와 다르다

```
telp_ptcr_prsr_yn  =  '0'  × 25건        ← 'Y' 로 비교하면 영원히 0건
```

스펙 문서에는 `CHAR NOT NULL` 이라고만 적혀 있고 값 정의가 없다. **에러가 아니라 "대상 없음"으로
보여서 알아채기 가장 어려운 종류의 결함**이라, `voice.source.flag.*` 로 빼 두었다.

### ③ 공통파일기본이 개발계에 없다

`TB_SMSM_CMFI_BS` 가 개발계 borami-db 에 없어 `REF_DEV` 참조 표로 대신한다(2. 모드 스위치).
조회에 실패하면 조립된 테이블명과 원인을 그대로 돌려준다.

---

## 7. 절대 바꾸면 안 되는 것

### T4 = 파일 1건 = 1행

정합성 규칙이 `TB_BATCH_EXEC_LOG.SUCCESS_CNT == Σ(T3·T4·T5)` 다. 이걸 어기면 배치 전체의
대사가 깨진다. `SKIPPED`(멱등으로 건너뛴 건)는 이번 배치가 처리한 것이 아니므로 T4 에 넣지 않는다.

### `CMMN_FILE_ENC_YN = 'N'` 인 파일

암호화되지 않은 파일이다. 복호화하면 **멀쩡한 원본이 깨진다.** `DecryptService` 가 먼저 거른다.

---

## 8. 패키지 구조

```
egovframework.unstructured.collector
├─ batch/      관리 화면 연동(/internal) · 스케줄 · 실행 잠금
├─ common/     음성·이미지가 같이 쓰는 기반
│  ├─ config/    VoiceProperties · VoiceModeState · VoiceDirState · 보라미 DataSource · TestApiBlockFilter
│  ├─ inbound/   동기화 폴더 대조 · 후처리 정리 · 보관
│  ├─ sync/      파일 수신 — FileArrivalWatcher · EsbFileNamingPolicy · 전화 파일 연계(EsbPhoneFileProvider)
│  ├─ decrypt/   복호화 — DecryptService · MediaDecryptor(RVS) · Noop / PhoneAria / MeetRvs
│  ├─ logging/   LogCollectorClient (T1 · T2 · T4)
│  ├─ transfer/  AgentConnectorClient — 에이전트 커넥터 bypass 전송(REST 청크)
│  ├─ health/    연계 상태 점검
│  ├─ model/ · util/
├─ voice/      접견·전화 음성 수집 · STT 파이프라인
│  ├─ controller/ VoiceBatchController
│  ├─ batch/      VoiceCollectService(확보/STT 워커 생산자-소비자) · IdempotencyGuard
│  ├─ source/     보라미 조회 — Jdbc / EsbHttp2Db
│  ├─ mapper/     BoramiVoiceMapper (MyBatis)
│  ├─ stt/        STT — Process / Genon / Npu · SttTempStore(전송 실패 시 전사 보존)
│  ├─ risk/       접견·전화 위험 신호(제논 WF9)
│  └─ transfer/   VoiceTransferDocument(전사 → 에이전트 커넥터 전송 문서)
└─ image/      수용자 이미지 수집
   ├─ controller/ ImageController · ImagePhotoFileController(/api/v1/image)
   ├─ batch/      ImageCollectService(본체)
   ├─ source/     ImageSourceService — 보라미 조회
   ├─ store/      ImageFileStore(복호화·저장) · InmatePhotoRepository(Admin DB 매핑)
   ├─ config/     ImageProperties(image.*) · AdminDb(Admin DB 풀 — 스프링 빈 DataSource 아님)
   └─ model/
```

---

## 9. 수용자 이미지 수집

| 단계 | 무엇을 | 어디서 |
|---|---|---|
| ① 최신 이미지 조회 | `IMAGE_SE_CD='1'`(사진) 중 수용자별 최신 1건의 `IMAGE_CMMN_FILE_ID` | 보라미 `TB_IRIM_BSIF_DS`(개발계 `ir`) |
| ② 문서ID | `CMMN_FILE_ID = IMAGE_CMMN_FILE_ID` 의 `DOC_ID` (+ 파일명 · 암호화 여부) | `TB_SMSM_CMFI_BS` |
| ③ 수신 · 확인 | 동기화 폴더(`receive-photo`)에서 이름 규칙대로 찾는다. `image.decrypt` 기본 `SKIP`(2026-11-27 · 사진은 평문으로 받는다 — 이미지인지만 확인) · `ENC_YN` 이면 RVS 키로 복호화 | 보라미 배치 · ESB |
| ④ 저장 · 매핑 | `{image.output-dir}/{교정번호}/{교정번호}_{순번}.{확장자}` → `TB_SRC_INMATE_PHOTO` UPSERT | Admin DB `kcais` |

- **사진 파일 제공(챗봇 연동)** — `GET /api/v1/image/photos/{corrNo}/file`. 챗봇 백엔드 파드는 이 PV 를 마운트하지 못해서
  매핑의 저장 경로에서 사진을 파일 그대로 내준다(클러스터 안에서만 — 서비스는 ClusterIP).
  `200` 사진 · `304`(ETag 일치) · `400` 교정번호 형식 오류 · `403` 매핑 경로가 저장소 · 그 수용자 폴더를 벗어남 ·
  `404` 매핑 없음 · 파일 없음 · `500` PV I/O 오류 · `503` Admin DB 조회 실패. 오류 본문은 `{"message"}` 하나다.
- **재실행해도 안전하다(멱등)** — 변경 없는 건은 다시 받지 않는다(`force` 로 다시). 다시 받는 건은 저장 파일을 원자적으로 덮어쓰고 매핑을 **UPSERT** 한다
- **UPSERT** — PostgreSQL 은 `INSERT … ON CONFLICT (corr_no) DO UPDATE … WHERE 기존 순번 <= 새 순번 RETURNING (xmax = 0)` 한 문장.
  옛 사진(순번이 작은 것)은 덮지 않는다(STALE)
- **건마다 격리** — 한 건의 수신·복호화·저장·매핑 오류는 그 건만 실패로 남기고 다음 건을 계속한다
- **커넥션을 잡고 기다리지 않는다** — 조회는 문장마다 빌렸다 반납, 파일 수신·복호화·저장은 트랜잭션 밖, 매핑만 짧은 트랜잭션 하나
- **이미지 확인** — 받은(또는 복호화한) 파일이 이미지(매직 넘버)가 아니면 저장하지 않고 실패

### Admin DB DDL — 배포 전에 관리자가 적용

`src/main/resources/db/admin/V1__tb_src_inmate_photo.sql` (PostgreSQL · `correction_ai.kcais`).
앱이 만들지 않는다. 적용 전에는 'DB 매핑' 단계가 실패로 남는다. 로컬 H2 는 `admin-schema-h2.sql` 로 자동 생성된다.

### 설정 (`image.*`)

| 키 | 기본 | 뜻 |
|---|---|---|
| `image.output-dir` (`IMAGE_OUTPUT_DIR`) | `{ROOT_DIR}/image` | 사진 저장소 — 배포에서는 **PV** 에 두어야 파드가 다시 떠도 남는다 |
| `image.workers` | 4 | 동시 처리 워커 |
| `image.chunk-size` (`IMAGE_CHUNK_SIZE`) | 2000 | 교정번호 커서 한 번에 읽는 수(총수 상한 아님) |
| `image.active-status-codes` | `Y,I,C` | 수집 대상 수용상태 |
| `image.decrypt` (`IMAGE_DECRYPT`) | `SKIP` | `SKIP` / `ENC_YN` |
| `image.update-photo-ref` | false | 매핑과 함께 `PHOTO_REF` 갱신 |
| `image.admin-db.url` (`ADMIN_DB_URL`) | 로컬 H2 · dev: `admin-db-fy9tjq4tsk.service-core…/correction_ai` | Admin DB |
| `ADMIN_DB_USERNAME` · `ADMIN_DB_PASSWORD` | — | 차트 Secret 으로 준다 |
| `voice.source.schema.irim` (`VOICE_SCHEMA_IRIM`) | dev·local `ir` | `TB_IRIM_BSIF_DS` 스키마 |
