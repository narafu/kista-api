package com.kista.api.admin.adapter.out.persistence.settings;

import com.kista.shared.support.DataJpaTestBase;
import tools.jackson.databind.ObjectMapper;
import com.kista.api.admin.domain.model.BenchmarkSettings;
import com.kista.api.admin.domain.model.RuntimeSettings;
import com.kista.api.benchmark.domain.model.EtfBenchmarkSymbol;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;


import static org.assertj.core.api.Assertions.assertThat;

@Tag("integration")
class RuntimeSettingsPersistenceAdapterIT extends DataJpaTestBase {

    @Autowired RuntimeSettingsJpaRepository repository; // 실제 PostgreSQL 저장소

    @Test
    void seededSettingsLoadAndSavedSettingsRoundTrip() {
        RuntimeSettingsPersistenceAdapter adapter = new RuntimeSettingsPersistenceAdapter(repository, new ObjectMapper());
        RuntimeSettings seeded = adapter.load();
        assertThat(seeded).isEqualTo(RuntimeSettings.defaults());

        // 승인 정책을 끈 설정을 저장한 뒤 다시 조회한다.
        RuntimeSettings changed = new RuntimeSettings(false, seeded.benchmarks());
        adapter.save(changed);
        assertThat(adapter.load()).isEqualTo(changed);
    }

    // brokers/strategies 섹션이 trading-core로 이동하기 전 저장된 행(두 키 잔존)도 그대로 읽힌다
    @Test
    void legacyRowWithTradingSectionsStillLoads() {
        RuntimeSettingsPersistenceAdapter adapter = new RuntimeSettingsPersistenceAdapter(repository, new ObjectMapper());
        repository.save(new RuntimeSettingsEntity(RuntimeSettingsPersistenceAdapter.SETTING_KEY,
                "{\"approvalRequired\":false,\"brokers\":{\"TOSS\":{\"enabled\":false}},\"strategies\":{}}"));

        RuntimeSettings loaded = adapter.load();

        assertThat(loaded.approvalRequired()).isFalse();
        assertThat(loaded.benchmarks()).isEqualTo(BenchmarkSettings.defaults());
    }

    // 저장된 benchmarks.etf JSON을 load()·loadForUpdate() 양쪽으로 읽는다
    private RuntimeSettings[] loadBoth(String etfJson) {
        RuntimeSettingsPersistenceAdapter adapter = new RuntimeSettingsPersistenceAdapter(repository, new ObjectMapper());
        repository.save(new RuntimeSettingsEntity(RuntimeSettingsPersistenceAdapter.SETTING_KEY,
                "{\"approvalRequired\":true,\"benchmarks\":{\"etf\":" + etfJson + "}}"));
        return new RuntimeSettings[]{adapter.load(), adapter.loadForUpdate()};
    }

    // 삭제된 ETF 심볼이 허용값에 남아 있어도 버리고 로드된다
    @Test
    void unsupportedEtfSymbolIsDroppedOnLoad() {
        for (RuntimeSettings loaded : loadBoth("{\"allowedValues\":[\"SPY\",\"ZZZ\",\"QQQ\"],\"defaultValue\":\"SPY\"}")) {
            assertThat(loaded.benchmarks().etf().allowedValues()).containsExactly(EtfBenchmarkSymbol.SPY, EtfBenchmarkSymbol.QQQ);
            assertThat(loaded.benchmarks().etf().defaultValue()).isEqualTo(EtfBenchmarkSymbol.SPY);
        }
    }

    // 기본값이 삭제되면 남은 첫 값, 전부 삭제되면 첫 심볼 하나로 대체된다
    @Test
    void etfDefaultFallsBackWhenDroppedOrAllDropped() {
        for (RuntimeSettings loaded : loadBoth("{\"allowedValues\":[\"ZZZ\",\"QQQ\"],\"defaultValue\":\"ZZZ\"}")) {
            assertThat(loaded.benchmarks().etf().defaultValue()).isEqualTo(EtfBenchmarkSymbol.QQQ);
        }
        for (RuntimeSettings loaded : loadBoth("{\"allowedValues\":[\"ZZZ\"],\"defaultValue\":\"ZZZ\"}")) {
            assertThat(loaded.benchmarks().etf().allowedValues()).containsExactly(EtfBenchmarkSymbol.values()[0]);
            assertThat(loaded.benchmarks().etf().defaultValue()).isEqualTo(EtfBenchmarkSymbol.values()[0]);
        }
    }
}
