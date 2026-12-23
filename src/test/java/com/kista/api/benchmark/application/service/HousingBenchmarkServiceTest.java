package com.kista.api.benchmark.application.service;

import com.kista.api.benchmark.domain.model.HousingBenchmarkPrice;
import com.kista.api.benchmark.domain.model.HousingPriceIndex;
import com.kista.api.benchmark.application.port.output.HousingBenchmarkFeedPort;
import com.kista.api.benchmark.application.port.output.HousingBenchmarkPricePort;
import com.kista.api.benchmark.application.port.output.HousingPriceIndexPort;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class HousingBenchmarkServiceTest {

    @Mock private HousingBenchmarkFeedPort feedPort;
    @Mock private HousingBenchmarkPricePort pricePort;
    @Mock private HousingPriceIndexPort indexPort;

    private HousingBenchmarkService service;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        service = new HousingBenchmarkService(feedPort, pricePort, indexPort);
    }

    @Test
    void fetchQuintilePrices_fetchesKbLandAptQteSalePricesAndUpsertsAllRows() {
        HousingBenchmarkPrice seoul = price("서울", "1100000000");
        when(feedPort.fetchAptQteSalePrices()).thenReturn(List.of(seoul));

        service.fetchQuintilePrices();

        ArgumentCaptor<List<HousingBenchmarkPrice>> captor = ArgumentCaptor.captor();
        verify(pricePort).upsertAll(captor.capture());
        assertThat(captor.getValue()).containsExactly(seoul);
    }

    @Test
    void fetchQuintilePrices_실패는_스케줄러가_알리도록_그대로_던진다() {
        when(feedPort.fetchAptQteSalePrices()).thenThrow(new RuntimeException("kbland api down"));

        assertThatThrownBy(service::fetchQuintilePrices).hasMessage("kbland api down");
        verify(pricePort, never()).upsertAll(any());
    }

    @Test
    void fetchWeeklyIndex_fetchesKbLandWeeklyIndexAndUpsertsAllRows() {
        HousingPriceIndex seoul = index("서울", "1100000000");
        when(feedPort.fetchWeeklyAptSalePriceIndex(2)).thenReturn(List.of(seoul));

        service.fetchWeeklyIndex(2);

        ArgumentCaptor<List<HousingPriceIndex>> captor = ArgumentCaptor.captor();
        verify(indexPort).upsertAll(captor.capture());
        assertThat(captor.getValue()).containsExactly(seoul);
    }

    @Test
    void fetchWeeklyIndex_실패는_스케줄러가_알리도록_그대로_던진다() {
        when(feedPort.fetchWeeklyAptSalePriceIndex(20)).thenThrow(new RuntimeException("kbland api down"));

        assertThatThrownBy(() -> service.fetchWeeklyIndex(20)).hasMessage("kbland api down");
        verify(indexPort, never()).upsertAll(any());
    }

    @Test
    void fetchQuintilePrices_0행이면_저장하지_않고_실패한다() {
        when(feedPort.fetchAptQteSalePrices()).thenReturn(List.of());

        assertThatThrownBy(service::fetchQuintilePrices)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("0행");
        verify(pricePort, never()).upsertAll(any());
    }

    @Test
    void fetchWeeklyIndex_0행이면_저장하지_않고_실패한다() {
        when(feedPort.fetchWeeklyAptSalePriceIndex(2)).thenReturn(List.of());

        assertThatThrownBy(() -> service.fetchWeeklyIndex(2))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("0행");
        verify(indexPort, never()).upsertAll(any());
    }

    private static HousingPriceIndex index(String regionName, String regionCode) {
        return new HousingPriceIndex(
                "KBLAND",
                "WEEKLY_APT_SALE_PRICE_INDEX",
                regionCode,
                regionName,
                LocalDate.of(2026, 7, 6),
                new BigDecimal("100.000000000000"),
                LocalDate.of(2026, 8, 3),
                Instant.parse("2026-08-03T00:00:00Z")
        );
    }

    private static HousingBenchmarkPrice price(String regionName, String regionCode) {
        return new HousingBenchmarkPrice(
                "KBLAND",
                "APT_QTE_SALE_PRICE",
                regionCode,
                regionName,
                LocalDate.of(2026, 6, 1),
                new BigDecimal("52600.990329"),
                new BigDecimal("86950.460240"),
                new BigDecimal("126352.960785"),
                new BigDecimal("181363.605443"),
                new BigDecimal("344468.133292"),
                new BigDecimal("6.548700530837"),
                LocalDate.of(2026, 6, 15),
                Instant.parse("2026-06-20T00:00:00Z")
        );
    }
}
