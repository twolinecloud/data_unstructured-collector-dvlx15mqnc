package egovframework.unstructured.collector.common.sync;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 전화 ESB — 연계 스펙 확정 전에는 수신 대기 없이 그 건을 바로 실패로 끊는다. */
class EsbPhoneFileProviderTest {

    @Test
    @DisplayName("스펙 미확정 — 요청 즉시 실패(300초 수신 대기로 넘어가지 않는다)")
    void specPendingFailsFast() {
        EsbPhoneFileProvider p = new EsbPhoneFileProvider();
        assertThat(p.mode()).isEqualTo("ESB");
        assertThatThrownBy(() -> p.request(null)).isInstanceOf(IllegalStateException.class)
                .hasMessage(EsbPhoneFileProvider.SPEC_PENDING);
    }
}
