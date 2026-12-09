package com.kista.api.admin.adapter.out.persistence.settings;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import com.kista.api.benchmark.domain.model.EtfBenchmarkSymbol;
import lombok.extern.slf4j.Slf4j;
import java.util.Arrays;
import java.util.List;
import com.kista.api.admin.domain.model.RuntimeSettings;
import com.kista.api.admin.application.port.output.RuntimeSettingsPort;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;


@Slf4j
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
class RuntimeSettingsPersistenceAdapter implements RuntimeSettingsPort {

    static final String SETTING_KEY = "runtime"; // 단일 런타임 설정 행 키

    private final RuntimeSettingsJpaRepository repository; // 설정 JPA 저장소
    private final ObjectMapper objectMapper; // JSON 직렬화 경계

    @Override
    public RuntimeSettings load() {
        // 행이 아직 없으면 운영 동작을 보존하는 안전 기본값을 반환한다.
        return repository.findById(SETTING_KEY)
                .map(RuntimeSettingsEntity::getSettingValue)
                .map(this::deserialize)
                .orElseGet(RuntimeSettings::defaults);
    }

    @Override
    public RuntimeSettings loadForUpdate() {
        // 누락 행을 원자적으로 복구한 뒤 가입 결정과 관리자 변경이 같은 잠금을 공유한다.
        repository.insertIfMissing(SETTING_KEY, serialize(RuntimeSettings.defaults()));
        return repository.findBySettingKeyForUpdate(SETTING_KEY)
                .map(RuntimeSettingsEntity::getSettingValue)
                .map(this::deserialize)
                .orElseThrow(() -> new IllegalStateException("런타임 설정 행이 초기화 후에도 없습니다."));
    }

    @Override
    public RuntimeSettings save(RuntimeSettings settings) {
        // 검증된 도메인 설정만 JSON 행으로 직렬화한다.
        repository.save(new RuntimeSettingsEntity(SETTING_KEY, serialize(settings)));
        return settings;
    }

    private String serialize(RuntimeSettings settings) {
        try {
            return objectMapper.writeValueAsString(settings);
        } catch (JacksonException e) {
            throw new IllegalArgumentException("runtime settings serialization failed", e);
        }
    }

    private RuntimeSettings deserialize(String json) {
        try {
            return objectMapper.treeToValue(dropUnsupportedEtfSymbols(dropLegacyTradingSections(objectMapper.readTree(json))), RuntimeSettings.class);
        } catch (JacksonException | IllegalArgumentException e) {
            throw new IllegalStateException("runtime settings deserialization failed", e);
        }
    }

    // brokers/strategies 섹션은 trading-core 소유(trading.trading_runtime_settings)로 이동했다 — 이동 이전에 저장된
    // 행에 남아 있는 두 키는 무시한다(다음 save()에서 자연히 사라진다). benchmarks 누락은 RuntimeSettings 생성자가 보충한다.
    private static JsonNode dropLegacyTradingSections(JsonNode root) {
        if (root instanceof ObjectNode node) {
            node.remove("brokers");
            node.remove("strategies");
        }
        return root;
    }

    // EtfBenchmarkSymbol에서 빠진 심볼이 저장 행에 남아 있으면 읽기 시점에 버려 로드 실패를 막는다(저장 시 검증은 그대로).
    private static JsonNode dropUnsupportedEtfSymbols(JsonNode root) {
        if (!(root.path("benchmarks").path("etf") instanceof ObjectNode etf) || !(etf.get("allowedValues") instanceof ArrayNode allowed)) {
            return root;
        }
        List<String> supported = Arrays.stream(EtfBenchmarkSymbol.values()).map(Enum::name).toList();
        // 지원하지 않는 허용값 제거
        allowed.valueStream().map(JsonNode::asString).filter(v -> !supported.contains(v))
                .toList().forEach(v -> log.warn("[설정] 지원하지 않는 ETF 벤치마크 심볼을 버립니다: {}", v));
        List<String> kept = allowed.valueStream().map(JsonNode::asString).filter(supported::contains).toList();
        // 전부 사라지면 첫 심볼 하나로, 기본값이 사라졌으면 남은 첫 값으로 대체한다
        List<String> result = kept.isEmpty() ? List.of(supported.get(0)) : kept;
        allowed.removeAll();
        result.forEach(allowed::add);
        if (!result.contains(etf.path("defaultValue").asString(""))) {
            etf.put("defaultValue", result.get(0));
        }
        return root;
    }
}
