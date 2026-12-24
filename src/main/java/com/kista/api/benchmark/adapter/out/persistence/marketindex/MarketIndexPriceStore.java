package com.kista.api.benchmark.adapter.out.persistence.marketindex;

import com.kista.api.benchmark.domain.model.IndexPrice;
import com.kista.api.benchmark.domain.model.SplitAdjustment;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

@Component
@RequiredArgsConstructor
public class MarketIndexPriceStore {

    private final MarketIndexPriceJpaRepository repository;

    // symbol의 [from, to] 구간 종가 (trade_date 오름차순)
    public List<IndexPrice> findBySymbolAndRange(String symbol, LocalDate from, LocalDate to) {
        return repository.findBySymbolAndTradeDateBetweenOrderByTradeDateAsc(symbol, from, to)
                .stream().map(MarketIndexPriceEntity::toDomain).toList();
    }

    // 저장된 마지막 거래일 — 없으면 empty (lazy backfill 시작점 판단)
    public Optional<LocalDate> findMaxTradeDate(String symbol) {
        return repository.findTop1BySymbolOrderByTradeDateDesc(symbol)
                .map(MarketIndexPriceEntity::getTradeDate);
    }

    // 같은 (symbol, tradeDate)가 있으면 종가를 덮어쓰고 없으면 추가한다
    @Transactional
    public void saveAll(List<IndexPrice> prices) {
        List<MarketIndexPriceEntity> inserts = new ArrayList<>();
        prices.stream().collect(Collectors.groupingBy(IndexPrice::symbol)).forEach((symbol, group) -> {
            // 같은 구간의 기존 행을 날짜로 찾아 있으면 덮어쓰고(dirty checking) 없으면 새로 넣는다
            LocalDate from = group.stream().map(IndexPrice::tradeDate).min(LocalDate::compareTo).orElseThrow();
            LocalDate to = group.stream().map(IndexPrice::tradeDate).max(LocalDate::compareTo).orElseThrow();
            Map<LocalDate, MarketIndexPriceEntity> existing = repository
                    .findBySymbolAndTradeDateBetweenOrderByTradeDateAsc(symbol, from, to).stream()
                    .collect(Collectors.toMap(MarketIndexPriceEntity::getTradeDate, Function.identity()));
            for (IndexPrice price : group) {
                MarketIndexPriceEntity entity = existing.get(price.tradeDate());
                if (entity != null) {
                    entity.changeClose(price.close());
                } else {
                    MarketIndexPriceEntity created = MarketIndexPriceEntity.from(price);
                    inserts.add(created);
                    existing.put(price.tradeDate(), created); // 입력에 같은 날짜가 또 오면 덮어쓰기로 처리
                }
            }
        });
        repository.saveAll(inserts);
    }

    // symbol의 through 이하 종가에 분할 비율을 곱한다 — 반영 건수 반환
    @Transactional
    public int applySplit(String symbol, SplitAdjustment adjustment) {
        return repository.scaleCloses(symbol, adjustment.through(),
                BigDecimal.valueOf(adjustment.numerator()), BigDecimal.valueOf(adjustment.denominator()));
    }
}
