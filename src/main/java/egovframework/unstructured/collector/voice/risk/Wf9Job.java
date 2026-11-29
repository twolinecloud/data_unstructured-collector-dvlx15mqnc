package egovframework.unstructured.collector.voice.risk;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.time.LocalDateTime;
import java.time.ZoneId;

/** 스풀 작업 하나 — {@code {spool}/{jobId}/job.json}. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record Wf9Job(
        String jobId,            // 폴더 이름 — 같은 녹음은 같은 이름(대기 중 중복 방지)
        String recFileId,        // 녹음 파일 ID(T4 · T5 REC_FILE_ID) — 접견 TARE_FILE_NO · 전화 VRFC_ESTL_ID
        String corrNo,           // 교정번호 — 로그 컬렉터 적재 키
        String kind,             // MEET · PHONE
        String occurredAt,       // 접견일자 / 통화 시작(KST · offset 없는 ISO)
        String execId,           // 스풀에 넣은 배치(T1) — 추적용 · 제논 실호출 정상 응답 뒤 이 배치의 폐기 상태를 폐기 완료로 적는다
        String contactId,        // 제논에 보내는 무작위 대체 ID(실제 키를 내보내지 않는다)
        String docFile,          // 가린 WF9 입력 문서 파일 이름
        Double cutSec,           // 앞부분 구간만 담았으면 그 길이(초 · D9)
        long createdAtMs,        // 스풀에 넣은 시각(epoch ms)
        int attempts,            // 실패한 횟수
        long nextAttemptAtMs,    // 다음 시도 가능 시각(epoch ms) — 0 이면 바로
        String lastError,        // 마지막 실패 요약(단계 · 코드만)
        long sendConfirmedAtMs   // 그 배치의 클라우드 전송(T2 SEND SUCCESS)을 확인한 시각(epoch ms)
) {

    static final ZoneId KST = ZoneId.of("Asia/Seoul");

    /** 실패 한 번을 적은 사본. */
    public Wf9Job failed(long nextAttemptAtMs, String lastError) {
        return new Wf9Job(jobId, recFileId, corrNo, kind, occurredAt, execId, contactId, docFile, cutSec, createdAtMs,
                attempts + 1, nextAttemptAtMs, lastError, sendConfirmedAtMs);
    }

    /** 전송 확인을 적은 사본 — 실패 횟수 · 다음 시도는 그대로. */
    public Wf9Job sendConfirmed(long atMs) {
        return new Wf9Job(jobId, recFileId, corrNo, kind, occurredAt, execId, contactId, docFile, cutSec, createdAtMs,
                attempts, nextAttemptAtMs, lastError, atMs);
    }

    /** 제논 {@code contact_type} — 접견 · 전화. */
    @JsonIgnore
    public String contactType() {
        return "PHONE".equals(kind) ? "전화" : "접견";
    }

    /** 로그 컬렉터 {@code contactSeCd} — VISIT 접견 · CALL 전화. */
    @JsonIgnore
    public String contactSeCd() {
        return "PHONE".equals(kind) ? "CALL" : "VISIT";
    }

    @JsonIgnore
    public LocalDateTime occurredLocal() {
        return LocalDateTime.parse(occurredAt);
    }

    /** 로그용 — 배치 로그와 같은 모양({@code meet-<recFileId>}). 교정번호는 넣지 않는다. */
    @JsonIgnore
    public String shortId() {
        return (kind == null ? "?" : kind.toLowerCase()) + "-" + recFileId;
    }
}
