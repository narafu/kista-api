package com.kista.tradingcore.calendar.adapter.out.persistence;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

interface UsMarketHolidayJpaRepository extends JpaRepository<UsMarketHolidayEntity, UUID> {

    boolean existsByTradeDate(LocalDate tradeDate);

    // 특정 기간의 휴장일 날짜만 조회 (월별 필터링에 사용) — Entity 대신 날짜만 읽는 프로젝션, 날짜순
    @Query("SELECT e.tradeDate FROM UsMarketHolidayEntity e WHERE e.tradeDate BETWEEN :start AND :end ORDER BY e.tradeDate")
    List<LocalDate> findTradeDatesBetween(@Param("start") LocalDate start, @Param("end") LocalDate end);

    @Query("SELECT COUNT(e) FROM UsMarketHolidayEntity e WHERE YEAR(e.tradeDate) = :year")
    long countByYear(@Param("year") int year);

    @Query("SELECT DISTINCT YEAR(e.tradeDate) FROM UsMarketHolidayEntity e ORDER BY YEAR(e.tradeDate)")
    List<Integer> findYearsWithHolidays();

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("DELETE FROM UsMarketHolidayEntity e WHERE YEAR(e.tradeDate) = :year")
    void deleteByYear(@Param("year") int year);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("DELETE FROM UsMarketHolidayEntity e WHERE YEAR(e.tradeDate) = :year AND MONTH(e.tradeDate) = :month")
    void deleteByMonth(@Param("year") int year, @Param("month") int month);
}
