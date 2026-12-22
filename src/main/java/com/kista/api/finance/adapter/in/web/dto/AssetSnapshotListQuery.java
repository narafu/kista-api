package com.kista.api.finance.adapter.in.web.dto;

import com.kista.api.finance.domain.model.AssetClass;
import com.kista.api.finance.domain.model.Market;
import org.jspecify.annotations.Nullable;

import java.util.UUID;

// 자산 기록 목록·내보내기 공용 선택 필터(month 밖) — 컨트롤러가 @ParameterObject로 받는다
public record AssetSnapshotListQuery(
        @Nullable UUID categoryId, // 하위 카테고리 포함
        @Nullable AssetClass assetClass, // 자산군
        @Nullable Market market, // 시장
        @Nullable UUID userId // 작성자 필터
) {}
