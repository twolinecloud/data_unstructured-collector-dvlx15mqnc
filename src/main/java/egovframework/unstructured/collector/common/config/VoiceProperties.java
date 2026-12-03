package egovframework.unstructured.collector.common.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.util.List;

/** 음성 수집 서비스 설정 — 외부 의존 4종을 각각 독립 스위치로 둔다. */
@ConfigurationProperties(prefix = "voice")
public record VoiceProperties(
        @DefaultValue Source source,
        @DefaultValue Broker broker,
        @DefaultValue Phone phone,
        @DefaultValue Sync sync,
        @DefaultValue Dirs dirs,
        @DefaultValue Decrypt decrypt,
        @DefaultValue Stt stt,
        @DefaultValue Batch batch,
        @DefaultValue Sim sim,
        @DefaultValue Acquire acquire,
        @DefaultValue Inbound inbound
) {

    /** 원천 파일(접견 녹음 · 수용자 사진)을 받아 오는 방식 — XVARM 제거(2026-11-26 회의 D2)의 전환 스위치. */
    public record Acquire(
            @DefaultValue("SYNCED") AcquireMode mode
    ) {}

    /** 동기화 폴더(보라미 배치가 넣어 주는 접견 · 사진 파일)를 읽는 규칙 — {@code acquire.mode=SYNCED} 에서만 쓴다(2단계). */
    public record Inbound(
            /** 파일 이름 규칙 — DOC_ID(확장자를 뺀 이름 = 공통파일 DOC_ID) · SAVE_NAME(1203 수집쿼리 SAVE_FILE_NM) · ORIGINAL(녹취 파일명) · MANIFEST(보라미 목록 파일) */
            @DefaultValue("DOC_ID") InboundNaming naming,
            /** {@code {YYYYMMDD}}(KST) 하위 폴더를 쓰나 — 날짜의 뜻이 미확정(Q-a)이라 찾을 때는 루트와 최근 N일을 모두 본다 */
            @DefaultValue("true") boolean dateSubdir,
            @DefaultValue("3") int lookbackDays,
            /** 쓰는 중으로 보고 목록에서 뺄 이름(Q-c). ⚠ 목록 기본값은 배열로 준다 — 문자열 하나("a,b")로 주면 원소가 1개가 된다 */
            @DefaultValue({"*.tmp", "*.part", ".*"}) List<String> ignorePatterns,
            @DefaultValue Reconcile reconcile,
            /** 동기화 파일을 지우는 때 — SUCCESS(처리에 성공한 건만) · NEVER(시험 · 실데이터) */
            @DefaultValue("SUCCESS") DeleteAfter deleteAfter,
            /** 대상 밖 · 실패로 남은 동기화 파일의 보관 일수(R3) */
            @DefaultValue("7") int retentionDays,
            /** ESB 후처리 — 대조로 도착이 확인된 파일을 정리 폴더(sorted-meet · sorted-photo 아래 (YYYYMMDD/))로 옮겨 읽는다. false = 수신 폴더에서 그대로 */
            @DefaultValue("true") boolean sort
    ) {
        public Inbound {
            ignorePatterns = (ignorePatterns == null) ? List.of() : List.copyOf(ignorePatterns);
        }

        /** 설정 없이 만들 때(시험)의 값 — 위 {@code @DefaultValue} 와 같다. */
        public static Inbound defaults() {
            return new Inbound(InboundNaming.DOC_ID, true, 3, List.of("*.tmp", "*.part", ".*"),
                    new Reconcile(300, 30, 1, ""), DeleteAfter.SUCCESS, 7, true);
        }
    }

    /** 기대 목록 대조 — 배치 한 번 보고, 모자라면 간격마다 다시 보며, 예산을 넘기면 그 건만 수집 실패(Q-e · Q-g). */
    public record Reconcile(
            @DefaultValue("300") int intervalSec,
            @DefaultValue("30") int budgetMin,
            /** 다시 연 배치(재처리)의 대조 횟수 — 기다리지 않는다 */
            @DefaultValue("1") int reopenRounds,
            /** 보라미 끝 표식 파일 이름 — 있으면 더 기다리지 않는다. 비우면 보지 않는다 */
            @DefaultValue("") String doneMarker
    ) {}

    /** 보라미 대상 조회 경로. */
    public record Source(
            @DefaultValue("MOCK") SourceMode mode,
            /** ESB_HTTP2DB 모드에서 쓸 연계 서버 주소. 표준 A 규약상 {@code https://{ip}:{port}/{인터페이스ID}} */
            @DefaultValue("") String esbBaseUrl,
            /** 인터페이스ID — 표준 A 명명규칙 {@code IF_송신(3)_수신(3)_일련(3)}. 미확정이라 설정으로 뺀다. */
            @DefaultValue("") String interfaceId,
            @DefaultValue Schema schema,
            @DefaultValue Flag flag,
            /** XVARM 연동 — DIRECT_JDBC(개발계 DB)에서 접견 4단 조인의 뒤 두 테이블을 어디서 볼지. */
            @DefaultValue("MOCK_DEV") XvarmMode xvarmMode,
            @DefaultValue XvarmMock xvarmMock,
            /** {@code MOCK (로컬 H2)} 가 보는 인메모리 DB. 기동 시 Mock 스키마·필터 검증 행을 깔고 시뮬레이션 데이터를 시딩한다. */
            @DefaultValue LocalH2 localH2,
            /** {@code 개발계 DB}(DIRECT_JDBC) 가 보는 실제 DB — 개발계 borami-db(PostgreSQL) 또는 운영 보라미(Oracle). */
            @DefaultValue DirectDb directDb,
            /** 대상 조회(접견 · 사진)에 XVARM 표({@code ASYSCONTENTELEMENT})를 붙일지. */
            @DefaultValue("NONE") XvarmJoin xvarmJoin
    ) {}

    /** 로컬 H2 Mock 보라미. */
    public record LocalH2(
            @DefaultValue("jdbc:h2:mem:borami;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE") String url,
            @DefaultValue("sa") String username,
            @DefaultValue("") String password,
            /** Hikari 최대 연결 수 — 개발계 DB 와 같게 둔다. {@link DirectDb#maxPoolSize()} 참고. */
            @DefaultValue("40") int maxPoolSize,
            /** 연결 누수 감지(ms) — {@link DirectDb#leakDetectionThresholdMs()} 참고. 0 이면 끈다. */
            @DefaultValue("30000") long leakDetectionThresholdMs
    ) {}

    /** DIRECT_JDBC(개발계 DB) 대상. */
    public record DirectDb(
            @DefaultValue("jdbc:postgresql://localhost:15433/borami") String url,
            @DefaultValue("") String driverClassName,
            @DefaultValue("borami") String username,
            @DefaultValue("") String password,
            @DefaultValue("3000") long connectTimeoutMs,
            /** Hikari 최대 연결 수 — 고동시성(STT 워커 30개 이상) 여유분. */
            @DefaultValue("40") int maxPoolSize,
            /** 연결 누수 감지(ms) — 빌려 간 연결이 이 시간 넘게 돌아오지 않으면 Hikari 가 빌린 자리의 스택과 함께 WARN 을 남긴다("Connection leak detection triggered"). */
            @DefaultValue("30000") long leakDetectionThresholdMs,
            /** 유휴 연결을 닫기까지(ms) — 시험이 끝나 최고치까지 늘었던 연결이 이만큼 쉬면 닫혀 0 으로 돌아간다. */
            @DefaultValue("60000") long idleTimeoutMs,
            /** false = 풀 없이 조회마다 연결·바로 끊음 · 동시 연결은 maxPoolSize 까지(운영 DB 프록시 · 11-16 회의). */
            @DefaultValue("true") boolean pooled
    ) {}

    /** XVARM DB MOCK(개발계) — 개발계 borami-db(PostgreSQL)에 우리가 만드는 두 테이블이 놓일 스키마. */
    public record XvarmMock(
            /** 공통파일기본 {@code tb_smsm_cmfi_bs} 를 만들 스키마 */
            @DefaultValue("sm") String schemaSmsm,
            /** XVARM {@code asyscontentelement} 를 만들 스키마 */
            @DefaultValue("xvarm") String schemaXvarm
    ) {}

    /** 보라미 테이블이 놓인 스키마. */
    public record Schema(
            /** 특이수용자상세·사용자통화내역 — 실제 {@code im} */
            @DefaultValue("") String imsc,
            /** 녹취파일내역 — 실제 {@code re} */
            @DefaultValue("") String rerd,
            /** 공통파일기본 — 실제 {@code sm} (2026-09-12 기준 borami-db 에 테이블 자체가 없음) */
            @DefaultValue("") String smsm,
            /** XVARM 콘텐츠 메타 — 실제 스키마 미확인 (borami-db 에 없음) */
            @DefaultValue("") String xvarm,
            /** 수용자 이미지 내역 {@code TB_IRIM_BSIF_DS} — 실제 {@code ir}(2026-09-29 개발계 확인) */
            @DefaultValue("") String irim
    ) {}

    /** 플래그 컬럼의 값 도메인 — ⚠ 스펙에 값이 적혀 있지 않아 하드코딩하면 안 된다. */
    public record Flag(
            /** {@code TELP_PCALL_RSPNS_YN} 의 '응답함' 값 — 수집쿼리 v5 가 녹음여부(RECRD_YN) 대신 본다 */
            @DefaultValue("Y") String respondedYes,
            /** {@code TELP_PTCR_PRSR_YN} 의 '특이수용자' 값 — 실DB 관측값은 '0' 계열이었다 */
            @DefaultValue("Y") String ptcrYes,
            /** {@code DEL_YN}·{@code RECRD_FILE_DEL_YN} 의 '삭제 안 됨' 값 */
            @DefaultValue("N") String notDeleted,
            /** {@code CMMN_FILE_ENC_YN} 의 '암호화됨' 값 */
            @DefaultValue("Y") String encrypted
    ) {}

    /** 보라미 WAS 안에 배포될 XVARM 브로커 호출 설정. */
    public record Broker(
            @DefaultValue("MOCK") BrokerMode mode,
            /** 브로커 주소. 기동 초기값이며, 시뮬레이터에서 런타임으로 바꿀 수 있다 ({@code VoiceModeState.brokerBaseUrl}). */
            @DefaultValue("") String baseUrl,
            /** 시뮬레이터의 원클릭 주소 프리셋. */
            List<Preset> presets,
            /** 추출 완료를 기다리는 폴링 간격. 브로커는 202 로 받고 상태를 따로 알려준다. */
            @DefaultValue("2000") long pollIntervalMs,
            @DefaultValue("120") int pollTimeoutSec
    ) {
        public Broker {
            presets = (presets == null) ? List.of() : List.copyOf(presets);
        }
    }

    /** 시뮬레이터에서 한 번에 고를 수 있는 주소 후보. */
    public record Preset(String label, String url) {}

    /** 전화 파일 연계 경로. 브로커(XVARM)와 무관한 별도 트랙이다. */
    public record Phone(
            @DefaultValue("MOCK") PhoneMode mode
    ) {}

    /** ESB 가 떨궈 준 파일을 집어오는 구간 — <b>대기 정책</b>만 둔다. 경로는 {@link Dirs} 에 있다. */
    public record Sync(
            /** 파일 크기가 이 시간만큼 그대로여야 "쓰기가 끝났다"고 본다. */
            @DefaultValue("1500") long stableCheckMs,
            @DefaultValue("300") int waitTimeoutSec,
            /** 수신 파일명 규칙. 표준 A 에 두 규칙이 병기되어 있어 확정 전까지 설정으로 둔다(Q7). */
            @DefaultValue("ORIGINAL") egovframework.unstructured.collector.common.sync.EsbFileNamingPolicy.Policy namingPolicy
    ) {}

    /** 디렉터리 5종 — ROOT_DIR 아래 표준 배치. */
    public record Dirs(
            /** ROOT_DIR. 비우면 OS 로 정한다({@code DeployEnvPreset}). */
            @DefaultValue("") String baseDir,
            @DefaultValue("") String receiveMeet,
            @DefaultValue("") String receivePhone,
            @DefaultValue("") String work,
            /** XVARM 접견 원본 음성 스토리지 — 시뮬레이션 데이터 생성이 DB 파일명과 1:1 인 경량 더미 파일을 여기에 쓴다. */
            @DefaultValue("") String xvarmOriginal,
            /** 사진 동기화 폴더 — {@code acquire.mode=SYNCED}(2단계)에서 보라미가 사진을 넣는 전용 폴더(회의 D5). */
            @DefaultValue("") String receivePhoto,
            /** ESB 후처리 정리 폴더(접견) — 비우면 {ROOT}/meet. 대조로 도착이 확인된 파일을 (YYYYMMDD/) 아래로 옮겨 둔다 */
            @DefaultValue("") String sortedMeet,
            /** ESB 후처리 정리 폴더(사진) — 비우면 {ROOT}/photo */
            @DefaultValue("") String sortedPhoto
    ) {}

    /** 시뮬레이션 데이터(개발계 DB 메타 + 물리 더미 파일) 생성 정책. */
    public record Sim(
            /** 기동 시 자동 생성(Clean &amp; Seed). 로컬(H2)은 켜고, 개발계는 버튼으로만 한다. */
            @DefaultValue("false") boolean seedOnStartup
    ) {}

    /** 복호화. 전화 건의 주체가 아직 확정되지 않아 기본은 SKIP 이다(계획서 11장 Q13). */
    public record Decrypt(
            @DefaultValue("SKIP") DecryptMode mode,
            /** 접견 파일 복호화 키 파일({@code rvs_key.txt}) 경로. 아직 미수령(Q8). */
            @DefaultValue("") String rvsKeyPath
    ) {}

    /** STT(NPU) 연동. */
    public record Stt(
            @DefaultValue("MOCK") SttMode mode,
            @DefaultValue("") String baseUrl,
            @DefaultValue("300") int timeoutSec
    ) {}

    /** 배치 스케줄·대상 조건. */
    public record Batch(
            // 고정 cron(dailyCron · periodicCron)은 2026-10-02 없앴다 — 실행 시각은 관리 화면(admin-api) 설정이 정한다 ({@code UnstructuredBatchScheduler}).
            /** 주기배치가 훑는 지연 폭(분). 회의 합의는 "20분 전 것까지". */
            @DefaultValue("20") int periodicLagMin,
            /** 스케줄 자동 실행 — 최종 안전 스위치. */
            @DefaultValue("false") boolean scheduleEnabled,
            /** 특별관리구분코드 — 조직(0)·마약(1)·관심(2)·엄격(3)·일일중점(5) */
            @DefaultValue({"0", "1", "2", "3", "5"}) List<String> speclMngSeCd,
            /** 접견구분코드 — 일반(예약 1)·일반(당일 4)·화상(5)·스마트(7) · 변호인(2)·돌봄(12) 제외(수집쿼리 v5) */
            @DefaultValue({"1", "4", "5", "7"}) List<String> adncSeCd,
            /** 한 번에 처리할 파일 상한(안전장치). */
            @DefaultValue("500") int maxFilesPerRun,
            /** 로그 컬렉터에 배치를 열 때 쓸 JOB_ID. 채번 작업코드는 JOB_ID 가 아니라 데이터 구분이 정한다(UNSTRUCTURED → UNS). */
            /** 로그 컬렉터에 보낼 JOB_ID — ⚠ 예전 값 {@code VOICE_BATCH} 는 컬렉터 enum 에 없어 EXEC_ID 가 {@code ...VOI...} 로 채번됐다. */
            @DefaultValue("VOICE_ANALYSIS") String jobId,
            /** 시뮬레이터에서 돌리는 배치의 JOB_ID. */
            @DefaultValue("TEST_BATCH") String testJobId,
            /** 로그 컬렉터 T1 의 {@code DATA_TYPE_CD}(공통코드 C01, 4종 고정) — 음성은 {@code UNSTRUCTURED}(비정형) 다 — ⚠ 예전 값 {@code VOICE} 는 C01 에 없는 코드였다. */
            @DefaultValue("UNSTRUCTURED") String dataTypeCd,
            /** STT 후 복호화 원본을 남길지. 기본은 삭제 — PII 보유를 최소화한다. */
            @DefaultValue("false") boolean retainSourceFile
    ) {}

    public enum SourceMode {
        MOCK,         // 내부 Mock 보라미(H2)
        DIRECT_JDBC,  // 개발계 DB 직접 조회
        ESB_HTTP2DB   // ESB 연계 서버 경유(HTTP2DB)
    }

    /** XVARM 연동 — MOCK_DEV(개발계 DB 에 우리가 만든 테이블) / REAL(실 XVARM DB·공통파일 테이블). */
    public enum XvarmMode {
        MOCK_DEV,  // 개발계 DB 에 우리가 만든 테이블
        REAL       // 실 XVARM DB · 공통파일 테이블
    }

    public enum BrokerMode {
        MOCK,  // 내부 Mock 브로커
        REST   // 실 브로커 REST 호출
    }

    /** 원천 파일 확보 — BROKER(건마다 XVARM 브로커 추출 · 지금) / SYNCED(보라미 동기화 폴더 대조 · 2단계). */
    public enum AcquireMode {
        BROKER,  // 건마다 XVARM 브로커 추출(지금)
        SYNCED   // 보라미 동기화 폴더 대조(2단계)
    }

    /** 대상 조회의 XVARM 표 — TRACE(LEFT JOIN 으로 FILEKEY · 브로커에 필요) / NONE(붙이지 않음). */
    public enum XvarmJoin {
        NONE,   // XVARM 표를 붙이지 않는다
        TRACE   // LEFT JOIN 으로 FILEKEY 를 가져온다(브로커에 필요)
    }

    /** 동기화 파일 이름 규칙(Q-a) — DOC_ID · SAVE_NAME · ORIGINAL(녹취 파일명) · MANIFEST(보라미 목록 파일). */
    public enum InboundNaming {
        DOC_ID,    // 문서 ID 로 된 파일명
        SAVE_NAME, // MEET_{교정번호}_{생성일}_{녹취키}_{공통파일ID} · PHOTO_{교정번호}_{생성일}_{순번}_{공통파일ID} (ref/1203_수집쿼리_전달용.sql)
        ORIGINAL,  // 녹취 원본 파일명
        MANIFEST   // 보라미 목록 파일로 이름을 잇는다
    }

    /** 동기화 파일을 지우는 때 — SUCCESS(처리 성공 뒤) · NEVER(지우지 않음). */
    public enum DeleteAfter {
        SUCCESS,  // 처리 성공 뒤 지운다
        NEVER     // 지우지 않는다
    }

    /** 전화 파일 연계 — MOCK(내부 더미 생성) / ESB(연계 프로바이더가 떨궈 주기를 대기). */
    public enum PhoneMode {
        MOCK,  // 내부 더미 생성
        ESB    // 연계 프로바이더가 떨궈 주기를 기다린다
    }

    public enum DecryptMode {
        SKIP,  // 복호화하지 않는다
        REAL   // 실제 복호화
    }

    /**
     * MOCK(고정 대본) / NPU(온프레미스 · 사양 미확정) / GENON(제논 GenOS 음성 API — 실호출 여부는 {@code genon.stt.mode}) / PROCESS(온프레미스 전처리 {@code /audio/process}).
     */
    public enum SttMode {
        MOCK,    // 고정 대본
        NPU,     // 온프레미스(사양 미확정)
        GENON,   // 제논 GenOS 음성 API(실호출 여부는 genon.stt.mode)
        PROCESS  // 온프레미스 전처리 audio/process — 전사 · 낱말 시각 · 운율을 한 번에(주소 · 호출 모드는 genon.stt)
    }
}
