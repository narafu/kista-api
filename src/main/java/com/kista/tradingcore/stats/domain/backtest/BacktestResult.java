package com.kista.tradingcore.stats.domain.backtest;

import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.time.LocalDate;
import java.util.List;

// 백테스트 실행 결과 — 자산 곡선 + 성과 요약 + 해석 주의사항 경고. 이 record가 그대로 응답이라 필드를 바꾸면 API가 바뀐다
@Schema(name = "BacktestResponse")
@NullMarked // @Nullable이 아닌 컴포넌트는 OpenAPI required
public record BacktestResult(
        List<BacktestPoint> points,      // 일별 자산 곡선
        BacktestSummary summary,         // 성과 요약
        @Schema(description = "두 번째 사이클부터 각 사이클이 시작된 날짜(points의 date와 같은 축, 오름차순). "
                + "첫 사이클 시작일(points[0].date)은 포함하지 않는다. 개수 = summary.cycleCount - 1 "
                + "(cycleCount는 진행 중인 마지막 사이클까지 센다). 사이클 전환이 없으면 빈 배열")
        List<LocalDate> cycleStartDates, // 두 번째 사이클부터 각 사이클 시작일 (points 날짜 축)
        List<String> warnings,           // 엔진 경고 + 체결 모델/현금흐름 안내
        @Schema(description = "DCA 백테스트 전용 집계 — DCA 요청(POST /api/backtest/dca)에만 있고 다른 전략은 null")
        @Nullable DcaBacktestStats dca   // DCA 전용 집계 — 그 외 전략은 null
) {
    // DCA 외 전략용 — DCA 집계 없음
    public BacktestResult(List<BacktestPoint> points, BacktestSummary summary, List<LocalDate> cycleStartDates, List<String> warnings) {
        this(points, summary, cycleStartDates, warnings, null);
    }
}
