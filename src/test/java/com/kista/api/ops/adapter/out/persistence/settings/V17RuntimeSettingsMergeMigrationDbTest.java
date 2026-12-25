package com.kista.api.ops.adapter.out.persistence.settings;

import com.kista.api.benchmark.domain.model.EtfBenchmarkSymbol;
import com.kista.api.ops.domain.model.RuntimeSettings;
import com.kista.shared.kernel.Broker;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.shared.support.DataJpaTestBase;
import com.kista.tradingcore.trading.domain.model.RecurringMode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

// V17(설정 두 행 합치기) SQL을 실 DB에서 다시 실행해 옛 값이 새 모양으로 그대로 옮겨지는지 확인한다.
// 옛 테이블을 지우는 배포(contract)에서 이 테스트도 함께 지운다
@Execution(ExecutionMode.SAME_THREAD)
class V17RuntimeSettingsMergeMigrationDbTest extends DataJpaTestBase {

    private static final Path V17 = Path.of("src/main/resources/db/migration/V17__runtime_settings_merge.sql"); // workingDir=루트

    // 기본값과 다른 값을 섞은 옛 정책 행 — 해당 없는 필드는 null로 저장돼 있다
    private static final String POLICY = """
            {"brokers": {"MOCK": {"enabled": true}, "TOSS": {"enabled": false}, "MERITZ": {"enabled": true}}, "strategies": {"VR": {"ticker": {"customizable": false, "defaultValue": "TQQQ", "allowedValues": ["TQQQ"]}, "enabled": true, "bandWidth": {"customizable": true, "defaultValue": 15, "allowedValues": [10, 15]}, "divisionCount": null, "intervalWeeks": {"customizable": true, "defaultValue": 2, "allowedValues": [1, 2, 4]}, "recurringMode": {"customizable": true, "defaultValue": "DEPOSIT", "allowedValues": ["DEPOSIT", "HOLD", "WITHDRAW"]}}, "DCA": {"ticker": {"customizable": true, "defaultValue": "QLD", "allowedValues": ["UPRO", "QLD"]}, "enabled": true, "bandWidth": null, "divisionCount": null, "intervalWeeks": null, "recurringMode": null}, "PRIVACY": {"ticker": {"customizable": false, "defaultValue": "SOXL", "allowedValues": ["SOXL"]}, "enabled": false, "bandWidth": null, "divisionCount": null, "intervalWeeks": null, "recurringMode": null}, "INFINITE": {"ticker": {"customizable": true, "defaultValue": "USD", "allowedValues": ["MAGX", "USD"]}, "enabled": true, "bandWidth": null, "divisionCount": {"customizable": true, "defaultValue": 30, "allowedValues": [20, 30]}, "intervalWeeks": null, "recurringMode": null}}}
            """;
    // root 행에 남아 있을 수 있는 옛 brokers·strategies는 기준이 아니다
    private static final String ROOT = """
            {"approvalRequired": false, "benchmarks": {"etf": {"defaultValue": "QQQ", "allowedValues": ["SPY", "QQQ"]}}, "brokers": {"TOSS": {"enabled": true}}, "strategies": {}}
            """;

    @Autowired JdbcTemplate jdbc;
    @Autowired RuntimeSettingsJpaRepository repository;

    @BeforeEach
    void clear() {
        jdbc.update("DELETE FROM public.admin_runtime_settings");
        jdbc.update("DELETE FROM trading.trading_runtime_settings");
    }

    @Test
    void 두_행을_한_행으로_합치고_정책은_trading_값을_쓴다() throws IOException {
        insertRoot("runtime", ROOT);
        insertPolicy();

        RuntimeSettings merged = migrateAndLoad();

        assertThat(merged.approvalRequired()).isFalse();
        assertThat(merged.benchmarks().etf().allowedValues()).containsExactly(EtfBenchmarkSymbol.SPY, EtfBenchmarkSymbol.QQQ);
        assertThat(merged.benchmarks().etf().defaultValue()).isEqualTo(EtfBenchmarkSymbol.QQQ);
        assertThat(merged.brokerEnabled(Broker.TOSS)).isFalse();
        assertThat(merged.brokerEnabled(Broker.MERITZ)).isTrue();
        var infinite = merged.strategy(StrategyType.INFINITE);
        assertThat(infinite.ticker().allowedValues()).containsExactly(StrategyTicker.MAGX, StrategyTicker.USD);
        assertThat(infinite.divisionCount().defaultValue()).isEqualTo(30);
        assertThat(infinite.bandWidth()).isNull();
        var vr = merged.strategy(StrategyType.VR);
        assertThat(vr.recurringMode().defaultValue()).isEqualTo(RecurringMode.DEPOSIT);
        assertThat(vr.bandWidth().allowedValues()).hasSize(2);
        assertThat(vr.intervalWeeks().allowedValues()).containsExactly(1, 2, 4);
        assertThat(merged.strategy(StrategyType.PRIVACY).enabled()).isFalse();
        assertThat(merged.strategy(StrategyType.DCA).ticker().defaultValue()).isEqualTo(StrategyTicker.QLD);
        // 직전 이미지가 읽는 옛 두 행은 그대로 남는다
        assertThat(jdbc.queryForObject("SELECT setting_value = ?::jsonb FROM public.admin_runtime_settings WHERE setting_key = 'runtime'", Boolean.class, ROOT)).isTrue();
        assertThat(jdbc.queryForObject("SELECT setting_value = ?::jsonb FROM trading.trading_runtime_settings WHERE setting_key = 'trading-policy'", Boolean.class, POLICY)).isTrue();
    }

    @Test
    void 옛_행이_없으면_기본값과_같다() throws IOException {
        assertThat(migrateAndLoad()).isEqualTo(RuntimeSettings.defaults());
    }

    @Test
    void 이미_새_행이_있으면_덮어쓰지_않는다() throws IOException {
        insertRoot(RuntimeSettingsPersistenceAdapter.SETTING_KEY, "{\"auth\": {\"approvalRequired\": true}}");
        insertRoot("runtime", ROOT);
        insertPolicy();

        assertThat(migrateAndLoad()).isEqualTo(RuntimeSettings.defaults());
    }

    private void insertRoot(String key, String json) {
        jdbc.update("INSERT INTO public.admin_runtime_settings (setting_key, setting_value) VALUES (?, ?::jsonb)", key, json);
    }

    private void insertPolicy() {
        jdbc.update("INSERT INTO trading.trading_runtime_settings (setting_key, setting_value) VALUES ('trading-policy', ?::jsonb)", POLICY);
    }

    private RuntimeSettings migrateAndLoad() throws IOException {
        jdbc.execute(Files.readString(V17, StandardCharsets.UTF_8));
        return new RuntimeSettingsPersistenceAdapter(repository, new ObjectMapper()).load();
    }
}
