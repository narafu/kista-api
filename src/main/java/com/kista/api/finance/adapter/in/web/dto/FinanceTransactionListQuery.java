package com.kista.api.finance.adapter.in.web.dto;

import com.kista.api.finance.domain.model.FinanceCategory;
import org.jspecify.annotations.Nullable;

import java.util.UUID;

// 거래 목록·내보내기 공용 쿼리(기간 밖) — 컨트롤러가 @ParameterObject로 받는다. 기간은 DateRangeQuery
public record FinanceTransactionListQuery(
        FinanceCategory.@Nullable Type type, // 카테고리 유형(INCOME·EXPENSE·SAVING)
        @Nullable UUID categoryId, // 하위 카테고리 포함
        @Nullable String memo, // 대소문자 무시 부분 일치
        @Nullable UUID userId, // 작성자 필터
        @Nullable String sort // <field>,<asc|desc>
) {}
