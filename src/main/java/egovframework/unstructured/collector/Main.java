package egovframework.unstructured.collector;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;
import egovframework.unstructured.collector.image.config.ImageProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.filter.CorsFilter;
import org.springframework.web.filter.ForwardedHeaderFilter;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.ServerResponse;

import egovframework.unstructured.collector.common.config.VoiceProperties;

import java.net.URI;
import java.util.TimeZone;

import static org.springframework.web.servlet.function.RequestPredicates.GET;
import static org.springframework.web.servlet.function.RouterFunctions.route;

/** 비정형 음성(접견·통화) 수집 서비스 진입점. */
@EnableScheduling
@EnableConfigurationProperties({VoiceProperties.class, ImageProperties.class,
        egovframework.unstructured.collector.common.transfer.AgentConnectorProperties.class,
        egovframework.unstructured.collector.batch.UnstructuredBatchProperties.class,
        egovframework.unstructured.collector.mock.MockDataProperties.class,
        egovframework.unstructured.collector.mock.SttDeidProperties.class,
        egovframework.unstructured.collector.voice.stt.genon.GenonSttProperties.class,
        egovframework.unstructured.collector.voice.risk.RiskWf9Properties.class})
@SpringBootApplication
public class Main {

    @Value("${service-path}")
    private String servicePath;

    private static final String PROPERTIES = "spring.config.location=classpath:/application.yml";

    public static void main(String[] args) {
        // DB 시간 표준 = KST(Asia/Seoul).
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Seoul"));
        new SpringApplicationBuilder(Main.class).properties(PROPERTIES).run(args);
    }

    @Bean
    public CorsFilter corsFilter() {
        final UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        final CorsConfiguration config = new CorsConfiguration();
        config.setAllowCredentials(true);
        config.addAllowedOriginPattern("*");
        config.addAllowedHeader("*");
        for (String m : new String[]{"OPTIONS", "HEAD", "GET", "PUT", "POST", "DELETE", "PATCH"}) {
            config.addAllowedMethod(m);
        }
        source.registerCorsConfiguration("/**", config);
        return new CorsFilter(source);
    }

    @Bean
    RouterFunction<ServerResponse> routerFunction() {
        return route(GET("/swagger"), req ->
                ServerResponse.temporaryRedirect(URI.create(servicePath + "/swagger-ui.html")).build());
    }

    @Bean
    ForwardedHeaderFilter forwardedHeaderFilter() {
        return new ForwardedHeaderFilter();
    }
}
