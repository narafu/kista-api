package com.kista.tradingcore.stats.domain.backtest;

import java.math.BigDecimal;
import java.time.LocalDate;
import com.kista.tradingcore.trading.domain.model.CycleRestartInput;
import com.kista.tradingcore.trading.domain.model.CycleRestartPolicy;
import com.kista.shared.kernel.StrategyType;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.trading.domain.creation.VrRampInput;
import com.kista.tradingcore.trading.domain.creation.VrRampParams;

// 백테스트 실행 입력 — 값 유효성 검증(인출식 최소자산 등)은 API 경계 책임이고 이 record는 입력을 그대로 담는다
public record BacktestCommand(
        StrategyType type,        // 백테스트할 전략 종류
        StrategyTicker ticker,    // 거래 종목
        LocalDate from,            // 시뮬레이션 시작일
        LocalDate to,              // 시뮬레이션 종료일
        BigDecimal seed,           // 시작 예수금 (USD, null이면 0 = 시드 없음)
        Integer divisionCount,     // INFINITE 전용 분할 수 (VR/PRIVACY는 무시)
        BigDecimal vrBandWidth,    // VR 전용 밴드 폭 (% 단위, 예: 15.00)
        Integer vrIntervalWeeks,   // VR 전용 롤오버 주기 (주)
        Integer vrRecurringAmount, // VR 전용 주기당 입출금액 (양수=적립, 0=거치, 음수=인출, null이면 0)
        BigDecimal vrInitialValue, // VR 전용 초기 V값 (null/0이면 첫 캔들 종가 × initialHoldings — 운영 등록과 동일 규칙)
        // 중간부터 시작 — 기존 보유 수량·평단가 (세 전략 공통, null/0이면 빈 포지션에서 시작)
        Integer initialHoldings,   // 시뮬레이션 시작 시점 기존 보유 수량 (null이면 0 = 빈 포지션)
        BigDecimal initialAvgPrice, // 시뮬레이션 시작 시점 기존 평단가 (initialHoldings>0이면 필수)
        VrRampInput vrRampInput,    // VR 전용 램프 8파라미터 입력 (null이거나 필드가 null이면 운영 기본값)
        CycleRestartInput cycleRestartInput // INFINITE/PRIVACY 사이클 종료 후 재시작 정책 (null이거나 빈 값은 자동 시작·재투자 100% — VR은 무시)
) {
    public BacktestCommand {
        if (seed == null) {
            seed = BigDecimal.ZERO; // 생략 = 시드 없음(보유 수량만으로 시작)
        }
        if (initialHoldings == null) {
            initialHoldings = 0; // 생략 = 빈 포지션
        }
        if (vrRecurringAmount == null) {
            vrRecurringAmount = 0; // 생략 = 거치
        }
        if (vrRampInput == null) {
            vrRampInput = VrRampInput.NONE; // 램프 전부 운영 기본값
        }
        // 비율 범위(0~100)는 시뮬레이션 전에 거절 — 엔진 도중 예외로 새지 않게
        if (cycleRestartInput != null) {
            cycleRestartInput.applyTo(CycleRestartPolicy.REINVEST_ALL);
        }
    }

    // 운영 전략 등록과 동일한 기본값 표로 정규화한 VR 램프 파라미터 — 서비스 검증과 엔진 시뮬레이션이 같은 값을 쓴다
    public VrRampParams vrRamp() {
        return vrRampInput.withDefaults(vrRecurringAmount);
    }

    // 사이클 재시작 정책 — 미입력 값은 자동 시작·전액 재투자(기존 백테스트 결과 호환)
    public CycleRestartPolicy cycleRestart() {
        return cycleRestartInput != null ? cycleRestartInput.applyTo(CycleRestartPolicy.REINVEST_ALL) : CycleRestartPolicy.REINVEST_ALL;
    }
}
