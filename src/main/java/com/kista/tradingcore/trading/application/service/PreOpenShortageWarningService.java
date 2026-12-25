package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.trading.application.event.PreOpenShortageWarningEvent;
import com.kista.tradingcore.trading.application.event.PreOpenShortageWarningEvent.Line;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyStore;
import com.kista.tradingcore.trading.application.port.output.TradingUserProfilePort;
import com.kista.tradingcore.trading.domain.model.NextOrdersPreview;
import com.kista.tradingcore.trading.domain.model.OrderPreviewWarning;
import com.kista.tradingcore.trading.domain.model.OrderPreviewWarning.Code;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.TradingAccount;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

// 노션 16번 A안 — 개장 배치(개장 시각) 전에 미리보기와 같은 판정(TradingPreviewService.previewBatch)으로 부족을 찾아 계좌별 1건 알린다.
// 조회 전용: 주문·원장·사이클을 쓰지 않고, 배치의 부족 처리(원장 축소·증권사 거절·알림)는 그대로 둔다.
// 증권사 조회 실패는 미리보기가 경고만 생략(fail-open)하므로 여기서도 알림 없이 넘어간다.
@Slf4j
@Service
@RequiredArgsConstructor
public class PreOpenShortageWarningService {

    // 접수 시 원장·증권사가 거절할 수 있는 부족만 — 미접수(BUY/SELL_UNPLACED)는 당일 주문이 생긴 뒤 판정이라 개장 전엔 대상이 아니다
    static final Set<Code> SHORTAGE_CODES = EnumSet.of(
            Code.LEDGER_SHORTFALL, Code.ACCOUNT_CASH_SHORTFALL, Code.ACCOUNT_CASH_PARTIAL, Code.HOLDINGS_SHORTFALL);
    // 계좌 주문가능 USD는 계좌 단위 값이라 계좌 안 전략 카드마다 같은 문장이 붙는다 — 알림에선 계좌 줄 하나로 합친다
    private static final Set<Code> ACCOUNT_WIDE_CODES = EnumSet.of(Code.ACCOUNT_CASH_SHORTFALL, Code.ACCOUNT_CASH_PARTIAL);

    private final StrategyStore strategyStore;
    private final TradingUserProfilePort userProfilePort; // 활성 사용자 id — 개장 배치와 같은 대상 필터
    private final TradingPreviewService previewService;   // 계좌 소유자 기준 일괄 미리보기 — 화면과 같은 판정
    private final ApplicationEventPublisher eventPublisher;

    // 반환: 경고를 보낸 계좌 수. 한 계좌 실패가 다른 계좌 점검을 막지 않도록 계좌마다 따로 잡는다
    public int warn(LocalDate tradeDate) {
        // 개장 배치와 같은 대상 — 활성 사용자의 ACTIVE 전략(정지 전략 카드는 미리보기에 보여도 주문이 나가지 않아 제외)
        List<Strategy> active = strategyStore.findAllActive(userProfilePort.findActiveUserIds());
        Map<UUID, List<Strategy>> byAccount = active.stream()
                .collect(Collectors.groupingBy(Strategy::accountId, LinkedHashMap::new, Collectors.toList()));
        int warned = 0;
        for (Map.Entry<UUID, List<Strategy>> entry : byAccount.entrySet()) {
            try {
                TradingPreviewService.OwnerPreviews owned = previewService.previewBatchForOwner(entry.getKey());
                List<Line> lines = shortageLines(entry.getValue(), owned.previews(), tradeDate);
                if (lines.isEmpty()) continue;
                TradingAccount account = owned.account();
                eventPublisher.publishEvent(new PreOpenShortageWarningEvent(account.userId(), account.nickname(), tradeDate, lines));
                warned++;
            } catch (RuntimeException e) {
                log.warn("[accountId={}] 개장 전 부족 점검·알림 실패 — 이 계좌 경고 생략: {}", entry.getKey(), e.getMessage());
            }
        }
        return warned;
    }

    // 전략 표시 순서대로 부족 줄을 모은다 — 계좌 단위 줄을 맨 앞에 1번만
    static List<Line> shortageLines(List<Strategy> strategies, Map<UUID, NextOrdersPreview> previews, LocalDate tradeDate) {
        Set<Line> accountWide = new LinkedHashSet<>();
        List<Line> perStrategy = new ArrayList<>();
        for (Strategy strategy : strategies.stream().sorted(Strategy.DISPLAY_ORDER).toList()) {
            NextOrdersPreview preview = previews.get(strategy.id());
            // 미리보기가 다른 거래일(휴장으로 다음 개장일)을 계산했으면 오늘 밤 배치와 무관 — 사이클 없음 등으로 빠진 전략도 생략
            if (preview == null || !tradeDate.equals(preview.tradeDate())) continue;
            for (OrderPreviewWarning warning : OrderPreviewWarning.of(preview)) {
                if (!SHORTAGE_CODES.contains(warning.code())) continue;
                if (ACCOUNT_WIDE_CODES.contains(warning.code())) {
                    accountWide.add(new Line(null, null, warning.code(), warning.detail()));
                } else {
                    perStrategy.add(new Line(strategy.type(), strategy.ticker(), warning.code(), warning.detail()));
                }
            }
        }
        List<Line> lines = new ArrayList<>(accountWide);
        lines.addAll(perStrategy);
        return lines;
    }
}
