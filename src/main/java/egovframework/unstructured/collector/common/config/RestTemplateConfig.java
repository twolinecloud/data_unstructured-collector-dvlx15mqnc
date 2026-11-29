package egovframework.unstructured.collector.common.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.web.client.RestTemplate;

import java.net.http.HttpClient;
import java.time.Duration;

/** 외부 호출용 RestTemplate. */
@Configuration
public class RestTemplateConfig {

    @Bean
    public RestTemplate voiceRestTemplate(ObjectMapper objectMapper, VoiceProperties props) {
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build());
        // 가장 오래 걸리는 호출(STT)에 맞춘다 — 오디오 한 건이 수 분 걸릴 수 있다.
        factory.setReadTimeout(Duration.ofSeconds(Math.max(props.stt().timeoutSec(), 60)));

        RestTemplate rt = new RestTemplate(factory);
        rt.getMessageConverters().removeIf(MappingJackson2HttpMessageConverter.class::isInstance);
        rt.getMessageConverters().add(new MappingJackson2HttpMessageConverter(objectMapper));
        return rt;
    }
}
