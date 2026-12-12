package com.kista.tradingcore.trading.domain.creation;

import com.kista.tradingcore.trading.domain.model.FieldRejectedException;
import java.math.BigDecimal;
import com.kista.tradingcore.trading.domain.model.RecurringMode;
import com.kista.tradingcore.trading.domain.model.StrategyCreationSettings;
import com.kista.shared.kernel.StrategyType;
import com.kista.shared.kernel.StrategyTicker;
import org.springframework.modulith.NamedInterface;

// 전략 등록 시 런타임 설정(StrategyCreationSettings) 기반 필드 해석 진입점
// 각 구현체는 type()으로 자기 타입을 선언하며, 서비스는 Map<StrategyType, StrategyCreationResolver>로 주입받아 사용
@NamedInterface("api")
public interface StrategyCreationResolver {

    // 이 리졸버가 담당하는 전략 타입
    StrategyType type();

    // ticker는 모든 전략 유형에서 생략 기본값·허용값·고정값 정책을 동일하게 적용한다.
    default ResolvedCreation resolve(StrategyCreationRequest request, StrategyCreationSettings settings) {
        StrategyTicker ticker = FieldRejectedException.attribute("ticker", () -> settings.ticker().resolve(request.ticker())); // 거절은 ticker에 귀속
        return resolveTypeFields(request, settings, ticker);
    }

    // 전략 타입별 고유 필드(division count / VR 파라미터 등) 해석
    ResolvedCreation resolveTypeFields(StrategyCreationRequest request, StrategyCreationSettings settings, StrategyTicker ticker);

    // signed recurringAmount를 런타임 설정의 UI 방향 enum으로 변환 — VR 리졸버 공용
    static RecurringMode recurringModeOf(int recurringAmount) {
        if (recurringAmount > 0) return RecurringMode.DEPOSIT;
        if (recurringAmount < 0) return RecurringMode.WITHDRAW;
        return RecurringMode.HOLD;
    }

    // 런타임 생성 정책을 적용한 뒤 저장·검증에 전달하는 값 묶음
    record ResolvedCreation(StrategyTicker ticker, int divisionCount, Integer intervalWeeks,
                             BigDecimal bandWidth, Integer recurringAmount) {}
}
