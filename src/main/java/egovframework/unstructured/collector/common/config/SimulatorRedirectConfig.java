package egovframework.unstructured.collector.common.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** 시뮬레이터 옛 주소 — 2026-09-30 {@code voice_collector_simulator.html} → {@code unstructured_collector_simulator.html} 로 이름을 바꿨다. */
@Configuration
public class SimulatorRedirectConfig implements WebMvcConfigurer {

    @Override
    public void addViewControllers(ViewControllerRegistry registry) {
        registry.addRedirectViewController("/voice_collector_simulator.html", "/unstructured_collector_simulator.html");
    }
}
