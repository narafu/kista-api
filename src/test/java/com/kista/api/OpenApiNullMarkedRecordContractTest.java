package com.kista.api;

import com.kista.api.architecture.ModuleGroups;
import com.kista.shared.kernel.Broker;
import com.kista.shared.kernel.Currency;
import com.kista.shared.kernel.OrderDirection;
import com.kista.tradingcore.trading.domain.model.OrderStatus;
import com.kista.shared.kernel.OrderType;
import com.kista.shared.platform.web.ErrorCode;
import com.kista.shared.support.NullMarkedRecordSpecGuard;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

// 한 애플리케이션 /api-docs가 @NullMarked record의 null성(required·nullable)을 와이어와 일치하게 싣는지 가드 — 받은 스펙은 build/openapi에 남긴다
// kista.role=web — worker 기동 잡(캘린더 적재·배치 재개)이 테스트에서 Alpaca·텔레그램을 실제로 부르지 않게 한다(공개 스펙은 web role이 서빙)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "kista.role=web")
@ActiveProfiles("test")
@Execution(ExecutionMode.SAME_THREAD) // 실 DB 연결 컨텍스트 로드
class OpenApiNullMarkedRecordContractTest {

    @LocalServerPort
    private int port; // RANDOM_PORT로 뜬 서버 포트

    @Test
    void NullMarked_record_스키마의_required와_nullable은_컴포넌트_null성과_일치한다() throws Exception {
        String spec = NullMarkedRecordSpecGuard.fetchSpec(port, Path.of("build/openapi/spec-root.json"));

        // web·매매 엔진·shared 모듈을 모두 본다
        NullMarkedRecordSpecGuard.Report report = NullMarkedRecordSpecGuard.verify(spec, ModuleGroups.all().toArray(String[]::new));

        assertThat(report.checked()).as("검증 대상 @NullMarked record 수(0이면 가드가 비어 있음)").isPositive();
        assertThat(report.violations()).isEmpty();
    }

    @Test
    void VrRampParams는_8필드_모두_required다() throws Exception {
        JsonNode schemas = schemas();

        // 패키지는 @NullMarked가 아니라 record에 직접 단 어노테이션으로 required가 채워진다
        assertThat(texts(schemas.path("VrRampParams").path("required")))
                .containsExactlyInAnyOrder("initialGradient", "gGraceWeeks", "gStepWeeks", "gMax",
                        "initialPoolLimitRate", "pGraceWeeks", "pStepWeeks", "poolLimitFloor");
    }

    @Test
    void 응답_enum_필드는_string이_아니라_enum_값_목록으로_실린다() throws Exception {
        JsonNode schemas = schemas();

        // 값 목록이 enum 이름과 같아야 한다 — 스키마명 충돌로 엉뚱한 enum이 걸리면 여기서 실패
        assertThat(texts(enumOf(schemas, "StrategyOrderResponse", "direction"))).containsExactlyInAnyOrderElementsOf(names(OrderDirection.values()));
        assertThat(texts(enumOf(schemas, "StrategyOrderResponse", "orderType"))).containsExactlyInAnyOrderElementsOf(names(OrderType.values()));
        assertThat(texts(enumOf(schemas, "StrategyOrderResponse", "status"))).containsExactlyInAnyOrderElementsOf(names(OrderStatus.values()));
        assertThat(texts(enumOf(schemas, "AccountLedgerTotalsResponse", "currency"))).containsExactlyInAnyOrderElementsOf(names(Currency.values()));
        assertThat(texts(enumOf(schemas, "AccountResponse", "broker"))).containsExactlyInAnyOrderElementsOf(names(Broker.values()));
        assertThat(texts(enumOf(schemas, "AdminPrivacyBaseOrderLine", "direction"))).containsExactlyInAnyOrderElementsOf(names(OrderDirection.values()));
        assertThat(texts(enumOf(schemas, "AdminPrivacyBaseOrderLine", "orderType"))).containsExactlyInAnyOrderElementsOf(names(OrderType.values()));
        assertThat(texts(enumOf(schemas, "AdminTradeResponse", "timing"))).containsExactlyInAnyOrder("AT_OPEN", "AT_CLOSE");
        assertThat(texts(enumOf(schemas, "BrokerMeta", "apiKeyExpirySource"))).containsExactlyInAnyOrder("NONE", "ESTIMATED");
        assertThat(texts(enumOf(schemas, "AssetSnapshotResponse", "market"))).containsExactlyInAnyOrder("DOMESTIC", "GLOBAL");
    }

    @Test
    void ErrorCode_스키마가_스펙에_실린다() throws Exception {
        // kista-ui gen:types가 ErrorCode 리터럴 유니온을 이 스키마에서 만든다 — ErrorCodeOpenApiCustomizer 빈 등록이 빠지면 여기서 실패
        assertThat(texts(schemas().path("ErrorCode").path("enum")))
                .containsExactlyInAnyOrderElementsOf(names(ErrorCode.values()));
    }

    // 받은 스펙의 components.schemas
    private JsonNode schemas() throws Exception {
        String spec = NullMarkedRecordSpecGuard.fetchSpec(port, Path.of("build/openapi/spec-root.json"));
        return JsonMapper.builder().build().readTree(spec).path("components").path("schemas");
    }

    // 스키마 속성의 enum 배열 — 속성이 enum이 아니면 빈 배열이라 단언이 실패한다
    private static JsonNode enumOf(JsonNode schemas, String schema, String property) {
        return schemas.path(schema).path("properties").path(property).path("enum");
    }

    private static List<String> texts(JsonNode array) {
        return array.valueStream().map(JsonNode::asString).toList();
    }

    private static List<String> names(Enum<?>[] values) {
        return Arrays.stream(values).map(Enum::name).toList();
    }
}
