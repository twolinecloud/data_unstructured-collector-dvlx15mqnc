package egovframework.unstructured.collector.common.transfer;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.util.Map;

/**
 * 테스트 컨텍스트에서만 도는 훅 — 에이전트 커넥터 주소가 비어 있으면 테스트용 로컬 커넥터를 가리킨다.
 * 명시한 주소(예: VoiceSendHeldTest 의 전용 서버)는 건드리지 않는다. 수신기와 서버는 컨텍스트마다 새로 만든다.
 */
public class TestConnectorInitializer implements ApplicationContextInitializer<ConfigurableApplicationContext> {

    @Override
    public void initialize(ConfigurableApplicationContext ctx) {
        TestConnectorReceiver receiver = new TestConnectorReceiver(null, new ObjectMapper());
        ctx.getBeanFactory().registerSingleton("testConnectorReceiver", receiver);
        String base = ctx.getEnvironment().getProperty("agent-connector.base-url");
        if (!StringUtils.hasText(base)) {
            TestConnectorServer server;
            try {
                server = new TestConnectorServer(receiver);
            } catch (IOException e) {
                throw new IllegalStateException("테스트 커넥터를 띄우지 못했다", e);
            }
            ctx.getEnvironment().getPropertySources().addFirst(new MapPropertySource(
                    "testConnector", Map.of("agent-connector.base-url", server.url())));
        }
    }
}
