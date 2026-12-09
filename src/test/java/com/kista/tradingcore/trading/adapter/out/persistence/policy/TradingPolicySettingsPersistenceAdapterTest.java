package com.kista.tradingcore.trading.adapter.out.persistence.policy;

import com.kista.shared.kernel.Broker;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.trading.domain.model.TradingPolicySettings;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class TradingPolicySettingsPersistenceAdapterTest {

    @Mock TradingPolicySettingsJpaRepository repository; // 영속 저장소 대역

    private TradingPolicySettingsPersistenceAdapter adapter; // 테스트 대상
    private ObjectMapper objectMapper; // 저장 JSON 생성기

    @BeforeEach
    void setUp() {
        // Boot 자동설정 ObjectMapper와 동일하게 미지 필드를 무시하도록 맞춘다(root RuntimeSettingsPersistenceAdapterTest와 동일 근거)
        objectMapper = JsonMapper.builder().disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build();
        adapter = new TradingPolicySettingsPersistenceAdapter(repository, objectMapper);
    }

    @Test
    void loadReturnsSafeDefaultsWhenRowIsMissing() {
        when(repository.findById(TradingPolicySettingsPersistenceAdapter.SETTING_KEY)).thenReturn(Optional.empty());

        assertThat(adapter.load()).isEqualTo(TradingPolicySettings.defaults());
    }

    @Test
    void saveSerializesWholePolicyIntoSingletonRow() {
        when(repository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        TradingPolicySettings saved = adapter.save(TradingPolicySettings.defaults());

        assertThat(saved).isEqualTo(TradingPolicySettings.defaults());
        verify(repository).save(argThat(entity ->
                entity.getSettingKey().equals(TradingPolicySettingsPersistenceAdapter.SETTING_KEY)
                        && entity.getSettingValue().contains("\"brokers\"")
                        && entity.getSettingValue().contains("\"strategies\"")));
    }

    @Test
    void loadDeserializesStoredJsonIntoPolicy() throws Exception {
        TradingPolicySettings expected = TradingPolicySettings.defaults();
        when(repository.findById(TradingPolicySettingsPersistenceAdapter.SETTING_KEY)).thenReturn(Optional.of(
                new TradingPolicySettingsEntity(TradingPolicySettingsPersistenceAdapter.SETTING_KEY, objectMapper.writeValueAsString(expected))));

        assertThat(adapter.load()).isEqualTo(expected);
    }

    @Test
    @DisplayName("brokers·strategies 섹션 자체가 없는 저장 JSON도 기본 섹션으로 채워져 로드된다")
    void loadBackfillsMissingSection() {
        when(repository.findById(TradingPolicySettingsPersistenceAdapter.SETTING_KEY)).thenReturn(Optional.of(
                new TradingPolicySettingsEntity(TradingPolicySettingsPersistenceAdapter.SETTING_KEY, "{}")));

        assertThat(adapter.load()).isEqualTo(TradingPolicySettings.defaults());
    }

    @Test
    @DisplayName("brokers 맵에 신규 enum 키(MOCK)가 없는 저장된 JSON도 defaults로 보충되어 로드된다")
    void loadBackfillsMissingBrokerEnumKey() throws Exception {
        ObjectNode root = (ObjectNode) objectMapper.valueToTree(TradingPolicySettings.defaults());
        ((ObjectNode) root.get("brokers")).remove("MOCK");
        when(repository.findById(TradingPolicySettingsPersistenceAdapter.SETTING_KEY)).thenReturn(Optional.of(
                new TradingPolicySettingsEntity(TradingPolicySettingsPersistenceAdapter.SETTING_KEY, objectMapper.writeValueAsString(root))));

        TradingPolicySettings loaded = adapter.load();

        assertThat(loaded.brokers()).containsKey(Broker.MOCK);
        assertThat(loaded.brokerEnabled(Broker.MOCK)).isTrue();
    }

    @Test
    @DisplayName("V23 이전 행의 삭제된 증권사 키(KIS·UPBIT·BINANCE)와 allowedIp 필드는 버리고 로드된다")
    void loadDropsRemovedBrokerKeysAndAllowedIp() throws Exception {
        ObjectNode root = (ObjectNode) objectMapper.valueToTree(TradingPolicySettings.defaults());
        ObjectNode brokers = (ObjectNode) root.get("brokers");
        brokers.properties().forEach(e -> ((ObjectNode) e.getValue()).putNull("allowedIp"));
        brokers.set("KIS", objectMapper.readTree("{\"enabled\": false, \"allowedIp\": null}"));
        brokers.set("UPBIT", objectMapper.readTree("{\"enabled\": false, \"allowedIp\": \"168.107.63.152\"}"));
        brokers.set("BINANCE", objectMapper.readTree("{\"enabled\": true, \"allowedIp\": \"168.107.63.152\"}"));
        when(repository.findById(TradingPolicySettingsPersistenceAdapter.SETTING_KEY)).thenReturn(Optional.of(
                new TradingPolicySettingsEntity(TradingPolicySettingsPersistenceAdapter.SETTING_KEY, objectMapper.writeValueAsString(root))));

        assertThat(adapter.load()).isEqualTo(TradingPolicySettings.defaults());
    }

    @Test
    @DisplayName("저장 JSON의 brokers에 사라진 enum 키(GONE)가 있어도 그 키를 버리고 로드된다")
    void loadDropsUnknownEnumKeys() throws Exception {
        ObjectNode root = (ObjectNode) objectMapper.valueToTree(TradingPolicySettings.defaults());
        ObjectNode brokers = (ObjectNode) root.get("brokers");
        brokers.set("GONE", brokers.get("MOCK").deepCopy());
        when(repository.findById(TradingPolicySettingsPersistenceAdapter.SETTING_KEY)).thenReturn(Optional.of(
                new TradingPolicySettingsEntity(TradingPolicySettingsPersistenceAdapter.SETTING_KEY, objectMapper.writeValueAsString(root))));

        TradingPolicySettings loaded = adapter.load();

        assertThat(loaded).isEqualTo(TradingPolicySettings.defaults());
        assertThat(loaded.brokers().keySet()).extracting(Enum::name).doesNotContain("GONE");
    }

    // INFINITE ticker 설정을 덮어쓴 저장 행을 만들어 로드한다
    private TradingPolicySettings loadInfiniteTicker(String allowedJson, String defaultValue) throws Exception {
        ObjectNode root = (ObjectNode) objectMapper.valueToTree(TradingPolicySettings.defaults());
        ObjectNode ticker = (ObjectNode) root.get("strategies").get("INFINITE").get("ticker");
        ticker.set("allowedValues", objectMapper.readTree(allowedJson));
        ticker.put("defaultValue", defaultValue);
        when(repository.findById(TradingPolicySettingsPersistenceAdapter.SETTING_KEY)).thenReturn(Optional.of(
                new TradingPolicySettingsEntity(TradingPolicySettingsPersistenceAdapter.SETTING_KEY, objectMapper.writeValueAsString(root))));
        return adapter.load();
    }

    @Test
    @DisplayName("capability 밖 ticker(UPRO)는 읽기 시점에 버리고 로드된다")
    void loadDropsTickerOutsideCapability() throws Exception {
        var ticker = loadInfiniteTicker("[\"SOXL\",\"UPRO\"]", "SOXL").strategy(StrategyType.INFINITE).ticker();

        assertThat(ticker.allowedValues()).containsExactly(StrategyTicker.SOXL);
        assertThat(ticker.defaultValue()).isEqualTo(StrategyTicker.SOXL);
    }

    @Test
    @DisplayName("기본값이 지원 밖이라 버려지면 남은 첫 허용값이 기본값이 된다")
    void loadFallsBackDefaultToFirstRemaining() throws Exception {
        var ticker = loadInfiniteTicker("[\"UPRO\",\"USD\",\"SOXL\"]", "UPRO").strategy(StrategyType.INFINITE).ticker();

        assertThat(ticker.allowedValues()).containsExactly(StrategyTicker.USD, StrategyTicker.SOXL);
        assertThat(ticker.defaultValue()).isEqualTo(StrategyTicker.USD);
    }

    @Test
    @DisplayName("허용값이 전부 지원 밖(삭제된 상수 포함)이면 capability 첫 ticker 하나로 대체된다")
    void loadFallsBackToFirstCapabilityTickerWhenAllDropped() throws Exception {
        var ticker = loadInfiniteTicker("[\"ZZZZ\",\"UPRO\"]", "ZZZZ").strategy(StrategyType.INFINITE).ticker();

        StrategyTicker first = StrategyType.INFINITE.capability().availableTickers().iterator().next();
        assertThat(ticker.allowedValues()).containsExactly(first);
        assertThat(ticker.defaultValue()).isEqualTo(first);
    }
}
