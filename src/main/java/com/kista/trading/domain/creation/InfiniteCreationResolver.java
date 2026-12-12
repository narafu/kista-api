package com.kista.trading.domain.creation;

import com.kista.trading.domain.model.FieldRejectedException;
import com.kista.trading.domain.model.StrategyCreationSettings;
import com.kista.kernel.StrategyType;
import com.kista.kernel.StrategyTicker;

public class InfiniteCreationResolver implements StrategyCreationResolver {

    @Override
    public StrategyType type() {
        return StrategyType.INFINITE;
    }

    @Override
    public ResolvedCreation resolveTypeFields(StrategyCreationRequest request, StrategyCreationSettings settings, StrategyTicker ticker) {
        // primitive 0은 요청 생략 sentinel이므로 설정 기본값으로 치환한다.
        int divisionCount = FieldRejectedException.attribute("divisionCount", () -> settings.divisionCount().resolve(request.divisionCount()));
        return new ResolvedCreation(ticker, divisionCount, null, null, null);
    }
}
