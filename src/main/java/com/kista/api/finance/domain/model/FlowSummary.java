package com.kista.api.finance.domain.model;

import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;

// 수입·소비·저축 한 유형의 기간 요약(응답 겸용)
@NullMarked
@Schema(name = "FlowSummaryResponse")
public record FlowSummary(
        @Schema(description = "기간 내 합계 (원화 정수). 연간 모드는 올해도 1월 1일~12월 31일", example = "3500000")
        long total,
        @Schema(description = "기간 내 거래 건수", example = "12")
        int count,
        @Schema(description = "전월 전체 합 (월간 모드만)")
        @Nullable Long previousTotal,
        @Schema(description = "전년 동기간 합 (연간 모드만)")
        @Nullable Long previousYearTotal,
        @Schema(description = "전년 동기간 합(previousYearTotal)과 비교할 선택 연도 합 — 올해면 1월 1일~오늘, 그 밖의 연도면 전체 (연간 모드만)")
        @Nullable Long comparableTotal,
        @Schema(description = "선택 연도 월평균 (원화 정수, 반올림). 월간 모드는 선택월 말일까지, 연간 모드의 올해는 이번 달 말일까지의 합으로 계산", example = "3200000")
        long yearlyAverage,
        @Schema(description = "수입 - 소비 - 저축 (수입 유형만)")
        @Nullable Long remaining,
        @Schema(description = "같은 기간 수입 대비 비율 0~1, scale 4 (수입 외 유형이고 수입 합계가 0보다 클 때만)", example = "0.4521")
        @Nullable BigDecimal incomeRatio
) {}
