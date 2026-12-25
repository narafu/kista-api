package com.kista.api.finance.adapter.in.web.dto;

import com.kista.api.finance.domain.model.FlowTrendPoint;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

public record FlowTrendResponse(
        @Schema(description = "오래된 순 추이 점")
        List<FlowTrendPoint> points
) {}
