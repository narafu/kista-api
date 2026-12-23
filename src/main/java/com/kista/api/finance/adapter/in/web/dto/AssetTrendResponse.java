package com.kista.api.finance.adapter.in.web.dto;

import com.kista.api.finance.domain.model.AssetSnapshotAggregates;

import java.util.List;

// 자산 추이 응답 봉투 — 월 오름차순, 모든 항목별 시계열을 한 번에 담는다
public record AssetTrendResponse(List<AssetSnapshotAggregates.TrendPoint> points) {}
