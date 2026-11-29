package egovframework.unstructured.collector.mock;

import egovframework.unstructured.collector.common.inbound.InboundKind;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.context.ApplicationEventPublisher;

import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.Set;

/** 시뮬레이션 · 더미 데이터를 만들고 난 뒤의 알림 — 동기화 폴더 방식이면 {@link SimInboundSync} 가 받아서 보라미 배치가 해 줄 일(동기화 폴더에 {@code {DOC_ID}.*} 넣기)을 흉내 낸다(XVARM 제거 2-7). */
public record SimSeededEvent(
        String source,           // 보낸 곳(로그 · 상태 표시)
        Set<InboundKind> kinds,  // 만든 종류 — 접견 · 사진
        LocalDateTime from,      // 접견을 만든 구간(포함) — null 이면 받는 쪽 기본(어제 00:00 ~ 지금)
        LocalDateTime to,        // 접견을 만든 구간(제외)
        DummyTarget target       // 만든 데이터의 용도 — 시뮬레이터({@code SIM}) · 대시보드({@code DMY})
) {

    private static final Logger log = LogManager.getLogger(SimSeededEvent.class);

    public SimSeededEvent {
        kinds = kinds == null || kinds.isEmpty() ? Set.of() : Set.copyOf(EnumSet.copyOf(kinds));
    }

    /** 보낸다 — 보낼 곳이 없거나(직접 만든 시험) 받는 쪽이 깨져도 데이터 생성은 그대로 끝난다. */
    public static void publish(ApplicationEventPublisher events, SimSeededEvent e) {
        if (events == null || e.kinds().isEmpty()) {
            return;
        }
        try {
            events.publishEvent(e);
        } catch (RuntimeException ex) {
            log.warn("[SimInbound] 생성 알림 처리 실패(데이터 생성은 그대로) — {} · {}", e.source(), ex.toString());
        }
    }
}
