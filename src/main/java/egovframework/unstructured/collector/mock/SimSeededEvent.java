package egovframework.unstructured.collector.mock;

import egovframework.unstructured.collector.common.inbound.InboundKind;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.context.ApplicationEventPublisher;

import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.Set;

/**
 * 시뮬레이션 · 더미 데이터를 <b>만들고 난 뒤</b>의 알림 — 동기화 폴더 방식이면 {@link SimInboundSync} 가 받아서 보라미 배치가
 * 해 줄 일(동기화 폴더에 {@code {DOC_ID}.*} 넣기)을 흉내 낸다(XVARM 제거 2-7).
 *
 * <p>보내는 곳: 음성 시뮬레이션({@code SimulationDataService} — 시드 · 대용량 · 성능) · 사진 시뮬레이션({@code ImageSimulationService}) ·
 * 더미 생성({@code DummyDataService.generate} — 대시보드 · 시뮬레이터 · E2E · 01:30 자동 생성이 모두 여기를 지난다).
 * DB 커밋 · 원본 파일 쓰기가 끝난 다음에 보낸다. 받는 쪽은 같은 스레드에서 돈다 — E2E 더미는 만든 직후 배치를 돌리므로
 * 파일이 그 전에 놓여 있어야 한다.</p>
 *
 * @param source     보낸 곳(로그 · 상태 표시) — {@code SIM_SEED} · {@code IMAGE_SIM} · {@code DUMMY}
 * @param kinds      만든 종류 — 접견 · 사진. 전화는 동기화 폴더와 무관하다
 * @param from       접견을 만든 구간(포함) — null 이면 받는 쪽 기본(어제 00:00 ~ 지금)
 * @param to         접견을 만든 구간(제외)
 * @param target     만든 데이터의 용도 — 시뮬레이터({@code SIM}) · 대시보드({@code DMY}). null 이면 둘 다
 */
public record SimSeededEvent(String source, Set<InboundKind> kinds, LocalDateTime from, LocalDateTime to, DummyTarget target) {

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
