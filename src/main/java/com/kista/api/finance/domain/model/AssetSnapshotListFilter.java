package com.kista.api.finance.domain.model;

import org.jspecify.annotations.Nullable;

import java.time.YearMonth;
import java.util.UUID;

// 자산 기록 목록·내보내기 조회 조건 — month 외는 모두 선택
public record AssetSnapshotListFilter(
        YearMonth month, // 한 달치(1일~말일)
        @Nullable UUID categoryId, // 하위 카테고리 포함
        @Nullable AssetClass assetClass, // 자산군
        @Nullable Market market, // 시장
        @Nullable UUID filterUserId, // 작성자
        @Nullable String memo // 메모 부분 일치(내보내기) — 빈 값은 필터 없음
) {}
