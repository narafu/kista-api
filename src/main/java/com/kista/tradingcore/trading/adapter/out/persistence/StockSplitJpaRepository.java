package com.kista.tradingcore.trading.adapter.out.persistence;

import com.kista.shared.kernel.StrategyTicker;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

interface StockSplitJpaRepository extends JpaRepository<StockSplitEntity, UUID> {

    // 분할 단위 동시 실행 직렬화용 row lock — 트랜잭션 종료까지 보유
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT s FROM StockSplitEntity s WHERE s.id = :id")
    Optional<StockSplitEntity> lockById(@Param("id") UUID id);

    List<StockSplitEntity> findAllByOrderByExDateDescTickerAsc();

    List<StockSplitEntity> findByTickerInAndExDateGreaterThanEqualOrderByExDateAsc(Collection<StrategyTicker> tickers, LocalDate exDateFrom);

    // UNIQUE(ticker, ex_date) 충돌 시 무시 — 반환값 1이면 삽입
    @Modifying(flushAutomatically = true)
    @Query(value = """
            INSERT INTO trading_ref.stock_split (id, ticker, ex_date, from_quantity, to_quantity, source, external_id, status)
            VALUES (:id, :ticker, :exDate, :fromQuantity, :toQuantity, :source, :externalId, :status)
            ON CONFLICT (ticker, ex_date) DO NOTHING
            """, nativeQuery = true)
    int insertIgnoringConflict(@Param("id") UUID id, @Param("ticker") String ticker, @Param("exDate") LocalDate exDate,
                               @Param("fromQuantity") BigDecimal fromQuantity, @Param("toQuantity") BigDecimal toQuantity,
                               @Param("source") String source, @Param("externalId") String externalId, @Param("status") String status);
}
