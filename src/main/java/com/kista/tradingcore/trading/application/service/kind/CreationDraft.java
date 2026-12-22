package com.kista.tradingcore.trading.application.service.kind;

import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.matching.domain.model.DcaStrategyConfig;
import com.kista.tradingcore.trading.domain.creation.ResolvedCreation;
import com.kista.tradingcore.trading.domain.creation.VrRampParams;
import com.kista.tradingcore.trading.domain.model.CycleRestartPolicy;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

// 신규 전략 저장 입력 — 같은 타입 인자(BigDecimal 7)의 자리 바뀜을 막으려고 묶는다
// resolved: 런타임 정책이 해석한 ticker·divisionCount·VR 주기/밴드/적립액, ramp: VR 등록일 때만 non-null,
// vrValue: VR V값(override 반영) — 비VR은 null, dca: DCA 등록일 때만 non-null
public record CreationDraft(UUID accountId, StrategyType type, CycleRestartPolicy cycleRestart, ResolvedCreation resolved,
                            VrRampParams ramp, BigDecimal initialDeposit, BigDecimal initialHoldings, BigDecimal initialAvgPrice,
                            BigDecimal marketPrice, BigDecimal startAmount, BigDecimal openAmount, BigDecimal vrValue,
                            LocalDate scheduledStart, DcaStrategyConfig dca) {}
