package com.kista.tradingcore.trading.adapter.out.persistence.policy;

import com.kista.tradingcore.trading.domain.model.TradingPolicySettings;
import com.kista.tradingcore.trading.application.port.output.TradingPolicySettingsPort;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;

import java.util.Iterator;
import java.util.List;
import java.util.Map;

@Slf4j
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
class TradingPolicySettingsPersistenceAdapter implements TradingPolicySettingsPort {

    static final String SETTING_KEY = "trading-policy"; // 단일 정책 행 키

    private final TradingPolicySettingsJpaRepository repository; // 정책 JPA 저장소
    private final ObjectMapper objectMapper; // JSON 직렬화 경계

    @Override
    public TradingPolicySettings load() {
        // 행이 아직 없으면 운영 동작을 보존하는 안전 기본값을 반환한다.
        return repository.findById(SETTING_KEY)
                .map(TradingPolicySettingsEntity::getSettingValue)
                .map(this::deserialize)
                .orElseGet(TradingPolicySettings::defaults);
    }

    @Override
    public TradingPolicySettings save(TradingPolicySettings settings) {
        // 검증된 정책만 JSON 행으로 직렬화한다 — 할당식 @Id라 save()가 upsert
        repository.save(new TradingPolicySettingsEntity(SETTING_KEY, serialize(settings)));
        return settings;
    }

    private String serialize(TradingPolicySettings settings) {
        try {
            return objectMapper.writeValueAsString(settings);
        } catch (JacksonException e) {
            throw new IllegalArgumentException("거래 정책 직렬화에 실패했습니다.", e);
        }
    }

    private TradingPolicySettings deserialize(String json) {
        try {
            JsonNode root = dropUnsupportedTickers(backfillMissingEnumKeys(objectMapper.readTree(json)));
            return objectMapper.treeToValue(root, TradingPolicySettings.class);
        } catch (JacksonException | IllegalArgumentException e) {
            throw new IllegalStateException("거래 정책 역직렬화에 실패했습니다.", e);
        }
    }

    // DB 행 저장 이후 Broker/StrategyType에 신규 enum 상수가 추가된 경우, 관리자가 아직 값을
    // 채워넣지 않은 새 키를 defaults()로 보충해 전체 앱 장애(누락 키 검증 실패) 대신 안전하게 로드되게 한다.
    private JsonNode backfillMissingEnumKeys(JsonNode root) {
        JsonNode defaultsNode = objectMapper.valueToTree(TradingPolicySettings.defaults());
        backfillSection((ObjectNode) root, defaultsNode, "brokers");
        backfillSection((ObjectNode) root, defaultsNode, "strategies");
        return root;
    }

    // 전략 capability에서 빠진 ticker(삭제된 enum 상수 포함)가 저장 행에 남아 있으면 읽기 시점에 버려
    // 도메인 검증 실패로 전체 로드가 깨지지 않게 한다. 저장 시 검증(400)은 그대로다.
    private JsonNode dropUnsupportedTickers(JsonNode root) {
        for (StrategyType type : StrategyType.values()) {
            JsonNode ticker = root.path("strategies").path(type.name()).path("ticker");
            if (!(ticker instanceof ObjectNode tickerNode) || !(tickerNode.get("allowedValues") instanceof ArrayNode allowed)) continue;
            List<String> supported = type.capability().availableTickers().stream().map(StrategyTicker::name).toList();
            // 지원하지 않는 허용값 제거
            allowed.valueStream().map(JsonNode::asString).filter(v -> !supported.contains(v))
                    .toList().forEach(v -> log.warn("[정책] 지원하지 않는 ticker를 버립니다: {}.{}", type, v));
            List<String> kept = allowed.valueStream().map(JsonNode::asString).filter(supported::contains).toList();
            // 전부 사라지면 첫 지원 ticker 하나로, 기본값이 사라졌으면 남은 첫 값으로 대체한다
            List<String> result = kept.isEmpty() ? List.of(supported.get(0)) : kept;
            allowed.removeAll();
            result.forEach(allowed::add);
            if (!result.contains(tickerNode.path("defaultValue").asString(""))) {
                tickerNode.put("defaultValue", result.get(0));
            }
        }
        return root;
    }

    private void backfillSection(ObjectNode root, JsonNode defaultsNode, String section) {
        ObjectNode defaultsSection = (ObjectNode) defaultsNode.get(section);
        // 섹션 자체가 없으면(구버전 행) 기본 섹션을 통째로 채운다
        if (!(root.get(section) instanceof ObjectNode sectionNode)) {
            root.set(section, defaultsSection);
            return;
        }
        // 삭제된 enum 상수 키(예: 삭제된 증권사)는 버린다 — DB 행은 관리자가 다시 저장할 때 바뀐다
        sectionNode.propertyNames().removeIf(name -> {
            if (defaultsSection.has(name)) return false;
            log.warn("[정책] 알 수 없는 키를 버립니다: {}.{}", section, name);
            return true;
        });
        Iterator<Map.Entry<String, JsonNode>> defaultFields = defaultsSection.properties().iterator();
        while (defaultFields.hasNext()) {
            Map.Entry<String, JsonNode> entry = defaultFields.next();
            if (!sectionNode.has(entry.getKey())) {
                sectionNode.set(entry.getKey(), entry.getValue());
            }
        }
    }
}
