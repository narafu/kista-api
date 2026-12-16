package com.kista.tradingcore.stats.adapter.in.web.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.Nullable;

import java.time.LocalDate;

// DCA 백테스트 입력 범위 — UI가 시작일 최소값을 막는 데 쓴다
public record DcaBacktestCoverageResponse(
        @Schema(description = "공포탐욕 조건을 쓸 수 있는 가장 이른 시작일 (미국 장 날짜). 공포탐욕 이력이 없으면 null")
        @Nullable LocalDate fearGreedFrom // 공포탐욕 조건 최소 시작일
) {}
