package com.kista.api.finance.adapter.in.web.dto;

import com.kista.api.finance.domain.model.AssetSnapshotCommand;
import com.kista.api.finance.domain.model.FinanceTransactionCommand;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.jspecify.annotations.Nullable;

import java.util.List;

// 자산/거래 기록을 한 번에 등록하는 요청 — 항목은 단건 등록과 같은 커맨드(AssetSnapshotCommand/FinanceTransactionCommand)를 그대로
// 써 검증(길이·금액 상한·날짜 범위)이 단건과 같다. 원소 null은 400(예전엔 NPE로 500).
// 소스월→대상월 복제는 프론트(kista-ui)에서 각 항목의 entryDate/transactionDate를 대상월로 채워 보내는 방식으로
// 처리하고, 이 API 자체는 순수 flat 배치 등록만 담당한다.
public record BulkFinanceRegisterRequest(
        @Valid @Size(max = 500, message = "자산 기록은 500건 이내여야 합니다.")
        @Nullable List<@NotNull(message = "자산 기록 항목이 비어 있습니다.") AssetSnapshotCommand> assets,
        @Valid @Size(max = 500, message = "거래 기록은 500건 이내여야 합니다.")
        @Nullable List<@NotNull(message = "거래 기록 항목이 비어 있습니다.") FinanceTransactionCommand> transactions
) {}
