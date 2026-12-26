package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.account.application.port.output.AccountPort;
import com.kista.tradingcore.broker.application.port.output.BrokerPricePort;
import com.kista.tradingcore.broker.application.service.BrokerCallGuard;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyStore;
import com.kista.tradingcore.trading.application.service.support.OwnedStrategy;
import com.kista.tradingcore.trading.domain.model.DepositAmounts;
import com.kista.tradingcore.trading.domain.model.FieldRejectedException;
import com.kista.tradingcore.trading.domain.model.InjectCapitalCommand;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.TradingAccount;
import com.kista.tradingcore.trading.domain.model.WithdrawCapitalCommand;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

// 투자금 추가·인출 진입점 — 전 전략 예수금·주식 추가·인출을 CapitalLedgerService 트랜잭션이 현재 사이클 안에서 바로 반영한다(VR도 새 사이클 없음).
// 이 클래스는 트랜잭션 밖이어야 한다(주식 추가의 현재가 HTTP, INFINITE 최소 시드 검사의 전일종가 HTTP). 소유권 재확인·잠금·쓰기는 CapitalLedgerService가 맡는다
@Service
@RequiredArgsConstructor
public class CapitalAdjustmentService {

    private final StrategyStore strategyStore;
    private final AccountPort accountPort;
    private final InfiniteMinSeedGuard minSeedGuard;
    private final CapitalLedgerService capitalLedger; // 추가·인출 DB 변경 본문(@Transactional)
    private final BrokerPricePort brokerPricePort;    // 주식 추가 현재가(VR V 증분·단가 미입력 대입)
    private final AccountBudgetLock budgetLock;       // 인출과 배치의 원장 판정~주문 저장 직렬화
    private final FullWithdrawalCycleRestarter cycleRestarter; // 무한매수 전량 인출로 끝난 사이클의 다음 사이클(인출 커밋 뒤)
    private final FullWithdrawalFillRefresher fillRefresher;   // 무한매수 전량 인출 직전 취소분 체결 재확인

    // 투자금 추가 — 매수단가는 INFINITE·DCA 필수(capability.requiresCapitalSharePrice), VR·PRIVACY는 비우면 현재가
    @Transactional(propagation = Propagation.NOT_SUPPORTED) // 현재가 HTTP 포함 — 트랜잭션 밖
    public void inject(UUID strategyId, UUID requesterId, InjectCapitalCommand cmd) {
        OwnedStrategy owned = OwnedStrategy.load(strategyStore, accountPort, strategyId, requesterId);
        Strategy strategy = owned.strategy();
        // HTTP 전에 싼 입력 검증부터 — 무효 요청으로 시세 조회를 낭비하지 않는다
        cmd.validate();
        DepositAmounts.requireScale(cmd.depositOrZero(), owned.currency());
        boolean addsShares = cmd.sharesOrZero() > 0;
        if (addsShares && cmd.sharePrice() == null && strategy.type().capability().requiresCapitalSharePrice()) {
            throw new FieldRejectedException("sharePrice", "이 전략은 주식을 추가할 때 매수단가를 입력해야 합니다.");
        }
        BigDecimal currentPrice = null;
        if (addsShares && (strategy.isVr() || cmd.sharePrice() == null)) {
            currentPrice = currentPrice(owned);
        }
        InjectCapitalCommand resolved = addsShares && cmd.sharePrice() == null ? cmd.withSharePrice(currentPrice) : cmd;
        capitalLedger.inject(strategyId, requesterId, resolved, strategy.isVr() ? currentPrice : null);
    }

    // 투자금 인출 — 전 전략 예수금·주식 인출, 장부 예수금·보유·startAmount만 차감(브로커 호출 없음)
    // 무한매수 보유를 모두 인출하면 원장 트랜잭션이 사이클을 끝내고, 커밋 뒤 같은 계좌 락 안에서 새 사이클을 연다(배치가 끝난 사이클을 좀비로 보기 전에). 알림은 락을 푼 뒤 보낸다
    @Transactional(propagation = Propagation.NOT_SUPPORTED) // 전일종가·체결 조회 HTTP 포함 — 트랜잭션 밖
    public void withdraw(UUID strategyId, UUID requesterId, WithdrawCapitalCommand cmd) {
        OwnedStrategy owned = OwnedStrategy.load(strategyStore, accountPort, strategyId, requesterId);
        // HTTP 전에 싼 입력 검증부터 — 무효 요청으로 시세 조회를 낭비하지 않는다
        CapitalLedgerService.requireValidWithdrawal(cmd, owned.currency());
        BigDecimal minSeed = minSeedGuard.minSeed(owned.strategy()); // INFINITE 외·조회 실패는 null(검사 건너뜀)
        fillRefresher.refresh(owned.strategy(), cmd.sharesOrZero(), owned.account().toBrokerRef());
        // 배치가 원장 잔여를 읽고 주문을 저장하는 사이에 인출이 끼면 둘 다 통과해 원장이 음수가 된다 — 같은 계좌 락으로 한쪽씩 처리한다
        List<Object> events = budgetLock.callForRequest(owned.account().id(), () ->
                capitalLedger.withdraw(strategyId, requesterId, cmd, minSeed)
                        .map(endedCycle -> cycleRestarter.restart(TradingAccount.from(owned.account()), endedCycle))
                        .orElse(List.of()));
        if (!events.isEmpty()) cycleRestarter.publish(strategyId, events);
    }

    // 계좌 증권사 현재가 — 장부 원가·V에 바로 쓰는 값이라 공용 시세로 대체하지 않는다
    // 응답에 종목 가격이 없는 것도 증권사 실패라 wrap 안에서 던져 502(BROKER_CALL_FAILED)로 맞춘다
    private BigDecimal currentPrice(OwnedStrategy owned) {
        Strategy strategy = owned.strategy();
        return BrokerCallGuard.wrap("현재가 조회", () -> {
            BigDecimal price = brokerPricePort.currentPrices(owned.account().toBrokerRef(), List.of(strategy.ticker()))
                    .get(strategy.ticker());
            if (price == null) {
                throw new IllegalStateException("현재가를 조회하지 못했습니다.");
            }
            return price;
        });
    }
}
