package egovframework.unstructured.collector.common.config;

import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import javax.sql.DataSource;

/**
 * 테스트 컨텍스트에서만 도는 훅 — 원천 DataSource 가 H2 URL 이면 테스트 스키마·시험 행을 올린다.
 * 운영 · 개발 · 로컬 설정은 jdbc:h2 가 아니므로 아무 일도 하지 않는다.
 */
public class BoramiTestDbInitializer implements ApplicationContextInitializer<ConfigurableApplicationContext> {

    @Override
    public void initialize(ConfigurableApplicationContext ctx) {
        String url = ctx.getEnvironment().getProperty("voice.source.direct-db.url");
        if (url == null || !url.toLowerCase().startsWith("jdbc:h2:")) {
            return;
        }
        ctx.getBeanFactory().addBeanPostProcessor(new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String name) {
                if ("directDataSource".equals(name) && bean instanceof DataSource ds) {
                    ResourceDatabasePopulator populator = new ResourceDatabasePopulator(
                            new ClassPathResource("schema-borami-test.sql"), new ClassPathResource("data-borami-test.sql"));
                    populator.setSqlScriptEncoding("UTF-8");
                    populator.execute(ds);
                }
                return bean;
            }
        });
    }
}
