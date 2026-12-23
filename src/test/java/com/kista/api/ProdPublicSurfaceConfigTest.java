package com.kista.api;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.ClassPathResource;

import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

// 운영이 HTTP로 여는 부가 경로를 고정한다 — actuator는 health만, OpenAPI 문서·Swagger UI는 끔.
// 지워지면 /actuator/prometheus·metrics(내부 지표·태그)와 /api-docs(관리자·내부 경로 목록)가 공개 도메인으로 다시 열린다.
// 컨텍스트 로드 없이 yaml만 파싱한다(SchedulerRoleConfigTest와 같은 방식)
class ProdPublicSurfaceConfigTest {

    private Properties prodYaml() {
        YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("application-prod.yml"));
        Properties props = yaml.getObject();
        assertThat(props).isNotNull();
        return props;
    }

    @Test
    void prod_exposesOnlyHealthActuatorEndpoint() {
        assertThat(prodYaml().getProperty("management.endpoints.web.exposure.include")).isEqualTo("health");
    }

    @Test
    void prod_enablesHealthProbes() {
        // Docker 헬스체크(readiness)와 Caddy health_uri(liveness)가 쓴다. 옛 키 management.health.probes.enabled는 Boot가 읽지 않는다
        assertThat(prodYaml().getProperty("management.endpoint.health.probes.enabled")).isEqualTo("true");
    }

    @Test
    void prod_disablesOpenApiDocsAndSwaggerUi() {
        Properties props = prodYaml();
        assertThat(props.getProperty("springdoc.api-docs.enabled")).isEqualTo("false");
        assertThat(props.getProperty("springdoc.swagger-ui.enabled")).isEqualTo("false");
    }
}
