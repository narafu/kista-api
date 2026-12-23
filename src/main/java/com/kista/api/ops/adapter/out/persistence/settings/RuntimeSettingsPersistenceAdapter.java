package com.kista.api.ops.adapter.out.persistence.settings;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import com.kista.api.benchmark.domain.model.EtfBenchmarkSymbol;
import lombok.extern.slf4j.Slf4j;
import java.util.Arrays;
import java.util.List;
import com.kista.api.ops.domain.model.RuntimeSettings;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.api.ops.application.port.output.RuntimeSettingsPort;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
class RuntimeSettingsPersistenceAdapter implements RuntimeSettingsPort {

    // 단일 런타임 설정 행 키 — V17이 옛 두 행(이 테이블의 'runtime', trading.trading_runtime_settings의 'trading-policy')을 합쳐 만든다.
    // 옛 키를 다시 쓰지 않는 이유: 순차 교체 중인 직전 이미지가 'runtime' 행을 옛 모양으로 읽고 쓴다
    static final String SETTING_KEY = "runtime-settings";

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
            throw new IllegalArgumentException("런타임 설정 직렬화에 실패했습니다.", e);
        }
    }

    private RuntimeSettings deserialize(String json) {
        try {
            JsonNode root = objectMapper.readTree(json);
            backfillMissingEnumKeys((ObjectNode) root);
            dropUnsupportedValues(root);
            return objectMapper.treeToValue(root, RuntimeSettings.class);
        } catch (JacksonException | IllegalArgumentException e) {
            throw new IllegalStateException("런타임 설정 역직렬화에 실패했습니다.", e);
        }
    }

    // DB 행 저장 이후 Broker/StrategyType에 신규 enum 상수가 추가된 경우, 관리자가 아직 값을
    // 채워넣지 않은 새 키를 defaults()로 보충해 전체 앱 장애(누락 키 검증 실패) 대신 안전하게 로드되게 한다.
    private void backfillMissingEnumKeys(ObjectNode root) {
        JsonNode defaults = objectMapper.valueToTree(RuntimeSettings.defaults());
        for (String section : List.of("brokers", "strategies")) {
            ObjectNode defaultsSection = (ObjectNode) defaults.get(section);
            // 섹션 자체가 없으면 기본 섹션을 통째로 채운다
            if (!(root.get(section) instanceof ObjectNode sectionNode)) {
                root.set(section, defaultsSection);
                continue;
            }
            // 삭제된 enum 상수 키(예: 삭제된 증권사)는 버린다 — DB 행은 관리자가 다시 저장할 때 바뀐다
            sectionNode.propertyNames().removeIf(name -> {
                if (defaultsSection.has(name)) return false;
                log.warn("[설정] 알 수 없는 키를 버립니다: {}.{}", section, name);
                return true;
            });
            defaultsSection.properties().forEach(entry -> {
                if (!sectionNode.has(entry.getKey())) sectionNode.set(entry.getKey(), entry.getValue());
            });
        }
    }

    // 지원 목록에서 빠진 ticker·ETF 심볼(삭제된 enum 상수 포함)이 저장 행에 남아 있으면 읽기 시점에 버려
    // 도메인 검증 실패로 전체 로드가 깨지지 않게 한다. 저장 시 검증(400)은 그대로다.
    private static void dropUnsupportedValues(JsonNode root) {
        for (StrategyType type : StrategyType.values()) {
            keepSupported(root.path("strategies").path(type.name()).path("fields").path("ticker"),
                    type.capability().availableTickers().stream().map(StrategyTicker::name).toList(), type + " ticker");
        }
        keepSupported(root.path("benchmarks").path("etf"),
                Arrays.stream(EtfBenchmarkSymbol.values()).map(Enum::name).toList(), "ETF 벤치마크 심볼");
    }

    // 허용값·기본값 한 칸에서 지원하지 않는 값을 버린다
    private static void keepSupported(JsonNode field, List<String> supported, String label) {
        if (!(field instanceof ObjectNode node) || !(node.get("allowedValues") instanceof ArrayNode allowed)) return;
        List<String> stored = allowed.valueStream().map(JsonNode::asString).toList();
        stored.stream().filter(v -> !supported.contains(v))
                .forEach(v -> log.warn("[설정] 지원하지 않는 {} 값을 버립니다: {}", label, v));
        List<String> kept = stored.stream().filter(supported::contains).toList();
        // 전부 사라지면 첫 지원 값 하나로, 기본값이 사라졌으면 남은 첫 값으로 대체한다
        List<String> result = kept.isEmpty() ? List.of(supported.getFirst()) : kept;
        allowed.removeAll();
        result.forEach(allowed::add);
        if (!result.contains(node.path("defaultValue").asString(""))) {
            node.put("defaultValue", result.getFirst());
        }
    }
}
