package com.kista.tradingcore.matching.domain.strategy;

import java.util.List;

// DCA 전략 전용 입력 — 이번 배치에서 판정할 규칙별 입력(입력 순서 유지, 빈 목록 = 판정할 규칙 없음)
// 같은 배치 앞 SELL 규칙 계획분 차감은 판정 결과에 의존하므로 plan()이 순회하며 적용한다
public record DcaInput(List<DcaCycleOrderStrategy.DcaRuleInputs> dueRules) implements PlanInput {

    public static final DcaInput EMPTY = new DcaInput(List.of());
}
