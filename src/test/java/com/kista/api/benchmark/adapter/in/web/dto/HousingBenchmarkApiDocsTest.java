package com.kista.api.benchmark.adapter.in.web.dto;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import com.kista.shared.platform.PlatformAutoConfiguration;
import com.kista.shared.platform.openapi.NullMarkedRecordModelConverter;
import com.kista.tradingcore.stats.adapter.in.web.dto.EquityCurveResponse;
import org.junit.jupiter.api.Test;
import org.springframework.boot.security.autoconfigure.actuate.web.servlet.ManagementWebSecurityAutoConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.security.autoconfigure.SecurityAutoConfiguration;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.modulith.events.config.EventPublicationAutoConfiguration;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(
        classes = HousingBenchmarkApiDocsTest.TestApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "springdoc.api-docs.path=/api-docs",
                // DataSource 자동구성을 뺀 슬라이스라 readiness 그룹의 db 인디케이터가 없다 — 그룹 구성 검증은 전체 컨텍스트 테스트가 맡는다
                "management.endpoint.health.validate-group-membership=false"})
class HousingBenchmarkApiDocsTest {
    @LocalServerPort
    int port;

    @Test
    void apiDocs는_nullable_객체_ref와_null을_별도_oneOf_분기로_생성한다() throws Exception {
        JsonNode schemas = apiDocsSchemas();
        JsonNode response = schemas.path("HousingBenchmarkComparisonResponse");
        JsonNode properties = response.path("properties");

        assertNullableReferenceUnion(
                properties.path("strategy"), "HousingBenchmarkStrategyInfo");
        assertNullableReferenceUnion(properties.path("summary"), "HousingBenchmarkSummary");
        assertNullableReferenceUnion(
                properties.path("currentExchangeRate"),
                "HousingBenchmarkCurrentExchangeRate");
        // @Nullable 컴포넌트는 required가 아니다
        assertThat(response.path("required")).noneSatisfy(required ->
                assertThat(required.asString()).isEqualTo("currentExchangeRate"));
        assertThat(schemas.path("HousingBenchmarkCurrentExchangeRate")
                .path("properties").path("source").path("enum"))
                .singleElement()
                .satisfies(value -> assertThat(value.asString()).isEqualTo("FRANKFURTER"));
    }

    @Test
    void apiDocs는_equity와_housing_point를_고유한_컴포넌트로_생성한다() throws Exception {
        JsonNode schemas = apiDocsSchemas();

        assertThat(schemas.path("EquityCurveResponse").path("properties")
                .path("points").path("items").path("$ref").asString())
                .endsWith("/EquityCurvePoint");
        assertThat(schemas.path("HousingBenchmarkComparisonResponse").path("properties")
                .path("points").path("items").path("$ref").asString())
                .endsWith("/HousingBenchmarkPoint");
        assertThat(propertyNames(schemas.path("EquityCurvePoint")))
                .containsExactlyInAnyOrder("date", "totalAsset", "principal");
        assertThat(propertyNames(schemas.path("HousingBenchmarkPoint")))
                .containsExactlyInAnyOrder(
                        "baseDate", "investmentIndex", "benchmarkIndex",
                        "investmentPeriodReturn", "benchmarkPeriodReturn");
    }

    private JsonNode apiDocsSchemas() throws Exception {
        // TestRestTemplate은 Boot 4.2에서 폐기, RestClient는 adapter.in.web 패키지 의존 금지(ArchUnit) — JDK HttpClient로 조회한다
        HttpResponse<String> response;
        try (HttpClient client = HttpClient.newHttpClient()) {
            response = client.send(
                    HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api-docs")).build(),
                    HttpResponse.BodyHandlers.ofString());
        }

        assertThat(response.statusCode()).isEqualTo(200);
        return new ObjectMapper().readTree(response.body())
                .path("components").path("schemas");
    }

    private static List<String> propertyNames(JsonNode schema) {
        List<String> names = new ArrayList<>();
        names.addAll(schema.path("properties").propertyNames());
        return names;
    }

    private static void assertNullableReferenceUnion(JsonNode property, String refName) {
        JsonNode oneOf = property.path("oneOf");
        assertThat(oneOf.isArray()).as(refName + " oneOf").isTrue();
        List<JsonNode> branches = new ArrayList<>();
        oneOf.forEach(branches::add);
        assertThat(branches).as(refName + " union branches").hasSize(2);
        JsonNode referenceBranch = branches.stream()
                .filter(branch -> branch.has("$ref"))
                .findFirst()
                .orElseThrow();
        JsonNode nullBranch = branches.stream()
                .filter(branch -> "null".equals(branch.path("type").asString()))
                .findFirst()
                .orElseThrow();

        assertThat(referenceBranch).isNotSameAs(nullBranch);
        assertThat(referenceBranch.path("$ref").asString()).endsWith("/" + refName);
        assertThat(referenceBranch.has("type")).isFalse();
        assertThat(nullBranch.has("$ref")).isFalse();
        assertThat(property.has("$ref")).isFalse();
        assertThat(property.has("type")).isFalse();
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration(exclude = {
            DataSourceAutoConfiguration.class,
            SecurityAutoConfiguration.class,
            UserDetailsServiceAutoConfiguration.class,
            ManagementWebSecurityAutoConfiguration.class,
            ServletWebSecurityAutoConfiguration.class,
            EventPublicationAutoConfiguration.class, // DataSource 없는 최소 컨텍스트라 Modulith EPR도 함께 제외
            PlatformAutoConfiguration.class // :shared 인프라(보안·JWT·JPA Auditing) — 스키마 문서 검증엔 불필요
    }, excludeName = "org.springframework.modulith.events.jdbc.JdbcEventPublicationAutoConfiguration") // package-private이라 클래스 참조 불가, 이름으로 제외
    @Import({SchemaController.class, NullMarkedRecordModelConverter.class}) // PlatformAutoConfiguration을 빼므로 컨버터를 명시 등록
    static class TestApplication {}

    @RestController
    static class SchemaController {
        @GetMapping("/housing-benchmark-schema")
        BenchmarkComparisonResponse schema() {
            return null;
        }

        @GetMapping("/equity-curve-schema")
        EquityCurveResponse equityCurve() {
            return null;
        }
    }
}
