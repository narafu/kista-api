package com.kista.api.finance.adapter.in.web.dto;

import com.kista.api.finance.domain.model.AssetSnapshotAggregates;

import java.util.List;

// 자산 구성비 응답 봉투 — 월 오름차순
public record AssetCompositionResponse(List<AssetSnapshotAggregates.CompositionColumn> columns) {}
