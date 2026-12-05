package egovframework.unstructured.collector.common.transfer;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** 에이전트 커넥터 전송 설정 — 파이프라인 마지막 단계 SEND 가 STT 결과를 넘기는 곳. */
@ConfigurationProperties(prefix = "agent-connector")
public record AgentConnectorProperties(
        @DefaultValue("REST") Mode mode,                              // REST · MOCK(시험 전용 내장 수신기)
        @DefaultValue("") String baseUrl,                             // REST 일 때 수신 서버 주소(경로 접두가 있으면 포함)
        @DefaultValue("/api/v1/learn/transfer") String transferPath,  // 수신 경로 — data-collector {@code collector.admin-integration.transfer-path} 와 같은 기본값
        @DefaultValue("true") boolean gzip,                           // 본문 gzip(Content-Encoding) — data-collector 와 같은 토글
        @DefaultValue("UNSTRUCTURED") String dataTypeCd,              // {@code X-Data-Type} · {@code header.dataTypeCd} — 비정형
        @DefaultValue("VOICE") String setTypeCd,                      // {@code header.setTypeCd} — 용도 구분(정형은 PREDICTION/LEARNING)
        @DefaultValue("50") int chunkRecords,                         // 청크 하나에 담을 레코드 수
        @DefaultValue("52428800") long maxPayloadBytes,               // 청크 하나의 직렬화 상한 — 넘으면 레코드 수를 줄여 더 잘게 나눈다(data-collector max-payload)
        @DefaultValue("3000") int connectTimeoutMs,                   // 연결 제한
        @DefaultValue("60000") int readTimeoutMs,                     // 응답 제한(소켓)
        @DefaultValue("500") int keepReceipts,                        // 화면 검증용으로 메모리에 남길 최근 수신증 수
        @DefaultValue("536870912") long mockMaxDecompressedBytes,     // 내장 수신기(MOCK) 해제 상한 — 넘으면 413(압축 폭탄 방어)
        @DefaultValue("60") int mockGapTimeoutSec                     // 내장 수신기 유실 판정 — 마지막 청크를 받고도 빈 순번이 이만큼 안 채워지면 INGEST-GAP
) {

    public enum Mode {
        MOCK,  // 내부 Mock 수신 — 시험 전용(운영 빌드에는 수신기가 없다)
        REST   // 실 커넥터 REST 호출
    }
}
