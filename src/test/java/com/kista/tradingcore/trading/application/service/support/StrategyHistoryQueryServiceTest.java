package com.kista.tradingcore.trading.application.service.support;

import com.kista.tradingcore.account.application.port.output.AccountPort;
import com.kista.tradingcore.trading.adapter.out.persistence.CyclePositionStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyStore;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;



@ExtendWith(MockitoExtension.class)
class StrategyHistoryQueryServiceTest {

    @Mock AccountPort accountPort;
    @Mock StrategyStore strategyStore;
    @Mock CyclePositionStore cyclePositionStore;
}
