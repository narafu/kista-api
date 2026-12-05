package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.account.application.port.output.AccountPort;
import com.kista.tradingcore.trading.application.port.output.StrategyPort;
import com.kista.tradingcore.trading.application.service.support.OwnedStrategy;
import com.kista.tradingcore.trading.domain.model.DepositAmounts;
import com.kista.tradingcore.trading.domain.model.FieldRejectedException;
import com.kista.tradingcore.trading.domain.model.InjectCapitalCommand;
import com.kista.tradingcore.trading.domain.model.ReconfigureVrCommand;
import com.kista.tradingcore.trading.domain.model.WithdrawCapitalCommand;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;

// 투자금 추가·인출 진입점 — VR은 현재가 HTTP·주문 취소를 부르는 VrReconfigureService 롤오버로 위임하고, 그 외는 CapitalLedgerService 트랜잭션이 쓴다.
// 둘 다 트랜잭션 밖이어야 한다(VR 위임의 외부 호출, INFINITE 최소 시드 검사의 전일종가 HTTP). 소유권 재확인·잠금·쓰기는 CapitalLedgerService가 맡는다
@Service
@RequiredArgsConstructor
public class CapitalAdjustmentService {

    private final StrategyPort strategyPort;
    private final AccountPort accountPort;
    private final InfiniteMinSeedGuard minSeedGuard;
    private final CapitalLedgerService capitalLedger; // 비VR 추가·인출 DB 변경 본문(@Transactional)
    private final VrReconfigureService vrReconfigure; // VR 추가·인출 = 재설정과 같은 강제 롤오버

    // 투자금 추가 — VR은 롤오버 위임(입력 형태 검증은 위임 전에 같은 기준으로)
    @Transactional(propagation = Propagation.NOT_SUPPORTED) // VR 위임이 현재가 HTTP·주문 취소 포함 — 트랜잭션 밖
    public void inject(UUID strategyId, UUID requesterId, InjectCapitalCommand cmd) {
        OwnedStrategy owned = OwnedStrategy.load(strategyPort, accountPort, strategyId, requesterId);
        if (!owned.strategy().isVr()) {
            capitalLedger.inject(strategyId, requesterId, cmd);
            return;
        }
        if ((cmd.shares() == null) != (cmd.sharePrice() == null)) { // 수량·단가 쌍 불일치는 단가 필드에 귀속(VR 분기만)
            throw new FieldRejectedException("sharePrice", "주식을 추가하려면 수량과 매수단가를 함께 입력해야 합니다.");
        }
        cmd.validate();
        DepositAmounts.requireScale(cmd.depositOrZero(), owned.currency());
        remapFields(Map.of("injectShares", "shares", "injectSharePrice", "sharePrice", "injectDeposit", "depositAmount"),
                () -> vrReconfigure.reconfigure(strategyId, requesterId, ReconfigureVrCommand.ofInjection(cmd)));
    }

    // 투자금 인출 — VR은 예수금·주식 인출을 롤오버로 위임, 그 외는 장부 예수금·startAmount만 차감(브로커 호출 없음)
    @Transactional(propagation = Propagation.NOT_SUPPORTED) // VR 위임·전일종가 HTTP 포함 — 트랜잭션 밖
    public void withdraw(UUID strategyId, UUID requesterId, WithdrawCapitalCommand cmd) {
        OwnedStrategy owned = OwnedStrategy.load(strategyPort, accountPort, strategyId, requesterId);
        if (owned.strategy().isVr()) {
            // HTTP 전에 싼 입력 검증부터 — 금액이 있으면 부호·자릿수, 둘 다 없으면 거절
            if (cmd.amount() != null) {
                CapitalLedgerService.requireValidWithdrawal(cmd.amount(), owned.currency());
            } else if (cmd.shares() == null) {
                throw CapitalLedgerService.amountRequired();
            }
            remapFields(Map.of("withdrawShares", "shares", "withdrawDeposit", "amount"),
                    () -> vrReconfigure.reconfigure(strategyId, requesterId, ReconfigureVrCommand.ofWithdrawal(cmd)));
            return;
        }
        if (cmd.shares() != null) {
            throw new FieldRejectedException("shares", "주식 인출은 VR 전략만 지원합니다.");
        }
        // HTTP 전에 싼 입력 검증부터 — 무효 요청으로 시세 조회를 낭비하지 않는다
        CapitalLedgerService.requireValidWithdrawal(cmd.amount(), owned.currency());
        BigDecimal minSeed = minSeedGuard.minSeed(owned.strategy()); // INFINITE 외·조회 실패는 null(검사 건너뜀)
        capitalLedger.withdraw(strategyId, requesterId, cmd, minSeed);
    }

    // 재설정 거절의 field를 이 엔드포인트의 요청 필드 이름으로 바꿔 다시 던진다(메시지 유지, 매핑에 없으면 그대로)
    private static void remapFields(Map<String, String> fields, Runnable step) {
        try {
            step.run();
        } catch (FieldRejectedException e) {
            String field = fields.get(e.field());
            if (field == null) throw e;
            throw new FieldRejectedException(field, e.getMessage());
        }
    }
}
