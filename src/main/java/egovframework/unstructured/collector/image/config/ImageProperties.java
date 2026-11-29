package egovframework.unstructured.collector.image.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** 수용자 이미지 수집 설정 — {@code image.*}. */
@ConfigurationProperties(prefix = "image")
public record ImageProperties(
        /** 사진을 가리키는 {@code TB_IRIM_BSIF_DS.IMAGE_SE_CD} 값 */
        @DefaultValue("1") String imageSeCd,
        /** 복호화한 사진을 둘 저장소. 비우면 {@code {ROOT_DIR}/image} */
        @DefaultValue("") String outputDir,
        /** 건을 동시에 처리할 워커 수(브로커 수신 · 복호화 · 저장 · 매핑). 이미지는 작아 확보·STT 처럼 나누지 않는다 */
        @DefaultValue("4") int workers,
        /** 청크 크기 — 보라미 최신 사진을 이 수만큼씩 {@code CORR_NO} 커서로 끝까지(0건이 나올 때까지) 조회·처리한다. */
        @DefaultValue("2000") int chunkSize,
        /** 수집 대상 수용상태 — 수용자기본 {@code TB_IRIM_PRBS_BS.ACMD_STTUS_CD} 가 이 값인 수용자만 사진을 받는다. */
        @DefaultValue({"Y", "I", "C"}) java.util.List<String> activeStatusCodes,
        /** 매핑과 함께 {@code TB_SRC_INMATE_BS.PHOTO_REF} 도 갱신할지. */
        @DefaultValue("false") boolean updatePhotoRef,
        @DefaultValue AdminDb adminDb,
        @DefaultValue("IMAGE_COLLECT") String jobId,
        /** 사진 복호화 — SKIP(기본 · 평문으로 받고 이미지 여부만 확인) | ENC_YN(예전 동작 · REAL 모드이고 암호화 표시면 RVS 키로 푼다). */
        @DefaultValue("SKIP") Decrypt decrypt
) {

    /** 사진 복호화 정책 — {@link ImageProperties#decrypt()}. */
    public enum Decrypt {
        /** 복호화하지 않는다(사진 평문 정책) — 받은 바이트를 그대로 저장하고 이미지인지만 확인한다 */
        SKIP,
        /** 예전 동작 — 복호화 모드 REAL 이고 원천이 암호화로 표시된 건만 푼다 */
        ENC_YN
    }

    /** Admin DB(교정 AI 플랫폼 DB · 스키마 {@code kcais}). */
    public record AdminDb(
            @DefaultValue("jdbc:h2:mem:admin;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE")
            String url,
            @DefaultValue("sa") String username,
            @DefaultValue("") String password,
            @DefaultValue("kcais") String schema,
            /** Hikari 최대 연결 수 — 매핑은 건마다 짧은 트랜잭션 하나라 워커 수보다 작아도 된다 */
            @DefaultValue("10") int maxPoolSize,
            @DefaultValue("3000") long connectTimeoutMs,
            /** 누수 감지(ms) — 매핑 트랜잭션은 수 ms 라 넉넉히 둔다. 0 이면 끈다 */
            @DefaultValue("30000") long leakDetectionThresholdMs
    ) {}
}
