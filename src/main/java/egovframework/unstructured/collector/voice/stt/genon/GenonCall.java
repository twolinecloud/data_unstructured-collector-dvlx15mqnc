package egovframework.unstructured.collector.voice.stt.genon;

import com.fasterxml.jackson.databind.JsonNode;

/** 제논 호출 한 번의 결과(성공만 — 실패는 {@link GenonSttException}). */
public record GenonCall(
        String mode,                 // MOCK · REST
        String path,                 // {@code /audio/transcribe} · {@code /audio/process}
        int status,                  // HTTP 상태(MOCK 은 200)
        long elapsedMs,              // 차례를 얻은 뒤 응답까지 — '동시 한도' 로 다시 보낸 대기를 포함한다
        long queuedMs,               // 이 프로세스 안에서 차례를 기다린 시간(동시 1건)
        int attempts,                // 보낸 횟수(다시 보내기 포함)
        JsonNode body,               // 제논 응답 본문 그대로 — 전사 텍스트가 들어 있다
        AudioInspector.Check audio   // 사전 검증 결과(보낸 파일의 포맷 · 크기 · 길이)
) {
}
