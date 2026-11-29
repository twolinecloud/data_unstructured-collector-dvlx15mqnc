package egovframework.unstructured.collector.voice.batch;

/** 배치 워커 구성 — XVARM 확보 워커와 STT 처리 워커를 따로 센다. */
public record Workers(
        int acquire,  // XVARM 확보 워커 수 — 접견은 브로커 추출, 전화는 파일 연계 수신까지
        int stt       // STT 처리 워커 수 — 복호화 · STT · 에이전트 커넥터 전송
) {

    public Workers {
        acquire = Math.max(1, acquire);
        stt = Math.max(1, stt);
    }

    /** 순차 — 확보 1 · STT 1. */
    public static Workers sequential() {
        return new Workers(1, 1);
    }

    /** 생산자-소비자로 돌리는가 — 둘 중 하나라도 1 보다 크면. */
    public boolean pipelined() {
        return acquire > 1 || stt > 1;
    }

    /** 로그·화면용 한 줄 — "확보 1 · STT 31". */
    public String describe() {
        return "확보 " + acquire + " · STT " + stt;
    }
}
