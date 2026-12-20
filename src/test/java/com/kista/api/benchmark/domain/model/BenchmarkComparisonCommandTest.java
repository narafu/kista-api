package com.kista.api.benchmark.domain.model;

import com.kista.shared.kernel.Currency;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BenchmarkComparisonCommandTest {

    private static final UUID USER_ID = UUID.randomUUID();
    private static final BenchmarkTarget SEOUL = new BenchmarkTarget.Housing("1100000000");

    private static BenchmarkComparisonCommand command(BenchmarkScope scope, UUID strategyId, LocalDate from, LocalDate to) {
        return new BenchmarkComparisonCommand(USER_ID, scope, strategyId, Currency.USD, SEOUL, from, to);
    }

    @Test
    void 전략_비교에는_전략이_필요하다() {
        assertThatThrownBy(() -> command(BenchmarkScope.STRATEGY, null, null, null))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("전략 비교에는 전략을 지정해야 합니다.");
    }

    @Test
    void 포트폴리오_비교에는_전략을_줄_수_없다() {
        assertThatThrownBy(() -> command(BenchmarkScope.PORTFOLIO, UUID.randomUUID(), null, null))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("포트폴리오 비교에는 전략을 지정할 수 없습니다.");
    }

    @Test
    void 비교_범위는_필수다() {
        assertThatThrownBy(() -> command(null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("비교 범위는 필수입니다.");
    }

    @Test
    void 역전된_기간은_거부한다() {
        assertThatThrownBy(() -> command(BenchmarkScope.PORTFOLIO, null, LocalDate.of(2026, 2, 1), LocalDate.of(2026, 1, 1)))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("시작일은 종료일 이후일 수 없습니다.");
    }

    @Test
    void 지역_코드가_비면_주택_대상을_만들_수_없다() {
        assertThatThrownBy(() -> new BenchmarkTarget.Housing(" "))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("지역 코드는 비어 있을 수 없습니다.");
    }

    @Test
    void 심볼이_없으면_ETF_대상을_만들_수_없다() {
        assertThatThrownBy(() -> new BenchmarkTarget.Etf(null))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("ETF 비교에는 심볼이 필요합니다.");
    }

    @Test
    void 값이_같은_요청은_같은_캐시_키다() {
        LocalDate from = LocalDate.of(2026, 1, 1);
        assertThat(command(BenchmarkScope.PORTFOLIO, null, from, null))
                .isEqualTo(command(BenchmarkScope.PORTFOLIO, null, from, null))
                .isNotEqualTo(new BenchmarkComparisonCommand(USER_ID, BenchmarkScope.PORTFOLIO, null, Currency.USD,
                        new BenchmarkTarget.Etf(EtfBenchmarkSymbol.SPY), from, null));
    }
}
