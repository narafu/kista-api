package com.kista.trading.application.service.support;

import com.kista.trading.domain.model.StrategyCycleSeedType;
import com.kista.trading.domain.model.StrategyStatus;
import com.kista.kernel.StrategyTicker;
import com.kista.kernel.StrategyType;
import com.kista.support.shared.FixedClockTestConfig;
import com.kista.account.application.port.output.AccountPort;
import com.kista.support.engine.TradingFixtures;
import com.kista.trading.application.port.output.CyclePositionPort;
import com.kista.trading.application.port.output.StrategyPort;
import com.kista.trading.domain.model.CyclePositionHistoryEntry;
import com.kista.trading.domain.model.Strategy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class StrategyHistoryQueryServiceTest {

    @Mock AccountPort accountPort;
    @Mock StrategyPort strategyPort;
    @Mock CyclePositionPort cyclePositionPort;
}
