package egovframework.unstructured.collector.common.sync;

import egovframework.unstructured.collector.common.config.VoiceModeState;
import egovframework.unstructured.collector.common.model.VoiceTarget;
import lombok.extern.log4j.Log4j2;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 전화 파일 공급 라우터 — 전화 전용 스위치({@code voice.phone.mode})를 따른다. */
@Log4j2
@Primary
@Component
public class PhoneFileProviderRouter implements PhoneFileProvider {

    private final VoiceModeState state;
    private final Map<String, PhoneFileProvider> byMode = new HashMap<>();

    public PhoneFileProviderRouter(VoiceModeState state, List<PhoneFileProvider> impls) {
        this.state = state;
        for (PhoneFileProvider impl : impls) {
            if (impl instanceof PhoneFileProviderRouter) {
                continue;   // 자기 자신은 제외 — 무한 위임을 막는다
            }
            byMode.putIfAbsent(impl.mode(), impl);   // 같은 모드가 둘이면 먼저 정렬된 것(@Order)을 쓴다
        }
        log.info("[PhoneFile] 사용 가능한 구현 — {}", byMode.keySet());
    }

    @Override
    public void request(VoiceTarget target) {
        PhoneFileProvider impl = byMode.get(mode());
        if (impl == null) {
            throw new IllegalStateException(
                    "전화 파일 공급 구현이 없다: " + mode() + " (등록: " + byMode.keySet() + ")");
        }
        impl.request(target);
    }

    @Override
    public String mode() {
        return state.phone().name();
    }
}
