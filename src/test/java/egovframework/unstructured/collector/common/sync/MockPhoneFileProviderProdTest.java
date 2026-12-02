package egovframework.unstructured.collector.common.sync;

import egovframework.unstructured.collector.common.config.MockDatasetState;
import egovframework.unstructured.collector.common.config.TestRunGuard;
import egovframework.unstructured.collector.common.config.VoiceDirState;
import egovframework.unstructured.collector.common.config.VoiceModeState;
import egovframework.unstructured.collector.common.config.VoiceProperties;
import egovframework.unstructured.collector.mock.ScenarioFaults;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

/** 운영 — 실제 통화 행에 무음 더미 파일을 붙이지 않는다. */
class MockPhoneFileProviderProdTest {

    @Test
    @DisplayName("운영 — 더미 전화 파일을 만들지 않고 그 건을 실패로 끊는다(수신 폴더 · 장애 표식을 건드리지 않음)")
    void prodRefusesDummyPhoneFile() {
        VoiceDirState dirs = mock(VoiceDirState.class);
        ScenarioFaults faults = mock(ScenarioFaults.class);
        MockPhoneFileProvider p = new MockPhoneFileProvider(mock(VoiceProperties.class), dirs, mock(EsbFileNamingPolicy.class),
                mock(MockDatasetState.class), mock(VoiceModeState.class), faults, TestRunGuard.blockAll());
        assertThatThrownBy(() -> p.request(null)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("운영 환경에서는 더미 전화 파일을 만들지 않습니다");
        verifyNoInteractions(dirs, faults);
    }
}
