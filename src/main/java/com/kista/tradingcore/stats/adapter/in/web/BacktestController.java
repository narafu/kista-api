package com.kista.tradingcore.stats.adapter.in.web;

import com.kista.tradingcore.stats.adapter.in.web.dto.BacktestQuery;
import com.kista.tradingcore.stats.adapter.in.web.dto.BacktestResponse;
import com.kista.tradingcore.stats.adapter.in.web.dto.DcaBacktestCoverageResponse;
import com.kista.tradingcore.stats.adapter.in.web.dto.DcaBacktestRequest;
import com.kista.tradingcore.stats.application.service.BacktestService;
import com.kista.tradingcore.stats.application.service.DcaBacktestService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@Tag(name = "백테스트", description = "과거 일봉 기반 전략 시뮬레이션")
@RestController
@RequestMapping("/api/backtest")
@RequiredArgsConstructor
public class BacktestController {

    private final BacktestService backtestService;
    private final DcaBacktestService dcaBacktestService;

    @Operation(summary = "전략 백테스트", description = "과거 일봉으로 전략을 시뮬레이션해 자산 곡선·성과 요약·해석 주의사항을 반환. "
            + "initialHoldings/initialAvgPrice로 기존 보유 포지션부터 시작하는 백테스트도 가능(seed=0 허용, 단 예수금과 보유 중 하나는 있어야 함). "
            + "VR은 운영 전략 등록과 같은 조건 — vrBandWidth/vrIntervalWeeks는 런타임 허용값만, 램프 8파라미터 미지정 시 recurringAmount별 기본값, "
            + "vrInitialValue 미지정(또는 0)이면 첫 거래일 종가 × initialHoldings(보유 없으면 0에서 bootstrap 매수로 시작). "
            + "cycleAutoStart·cycleReinvestPercent(INFINITE/PRIVACY): cycleAutoStart=false면 첫 사이클 종료 후 매매 중단(기본 true), "
            + "cycleReinvestPercent=새 사이클에 넣을 수익 비율 0~100(기본 100=전액 이월, 0=시작 금액 유지 — 넣지 않은 수익은 유휴 현금).")
    @GetMapping
    public BacktestResponse run(
            @AuthenticationPrincipal UUID userId, // 로그인 확인 전용 — 백테스트는 계좌와 무관해 소유권 검증 없음
            @Valid @ParameterObject BacktestQuery query) {
        return BacktestResponse.from(backtestService.run(query.toCommand()));
    }

    @Operation(summary = "DCA 백테스트", description = "DCA 규칙(운영 등록과 같은 모양, 규칙 키 없음)으로 과거 일봉을 시뮬레이션한다. "
            + "판정은 운영 DCA 커널을 그대로 쓰고, 지표는 배당 수정 종가로 계산한다. "
            + "cashFlowMode 미입력이면 meta dcaCashFlowModeDefault. "
            + "공포탐욕 조건이 있으면 시작일이 GET /api/backtest/dca/coverage의 fearGreedFrom 이후여야 한다(아니면 400). "
            + "응답 summary의 수익률·MDD는 입금을 뺀 시간가중 지수 기준이고, 넣은 돈 대비 결과는 dca.principalReturnRate다.")
    @PostMapping("/dca")
    public BacktestResponse runDca(
            @AuthenticationPrincipal UUID userId, // 로그인 확인 전용 — 백테스트는 계좌와 무관해 소유권 검증 없음
            @Valid @RequestBody DcaBacktestRequest request) {
        return BacktestResponse.from(dcaBacktestService.run(request.toCommand()));
    }

    @Operation(summary = "DCA 백테스트 데이터 범위", description = "공포탐욕 조건을 쓸 수 있는 가장 이른 시작일. 이력이 없으면 null")
    @GetMapping("/dca/coverage")
    public DcaBacktestCoverageResponse dcaCoverage(@AuthenticationPrincipal UUID userId) {
        return new DcaBacktestCoverageResponse(dcaBacktestService.fearGreedStartDate());
    }
}
