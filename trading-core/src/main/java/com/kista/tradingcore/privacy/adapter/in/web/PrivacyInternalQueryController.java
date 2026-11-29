package com.kista.tradingcore.privacy.adapter.in.web;

import com.kista.shared.contract.privacy.PrivacyTradeBaseResponse;
import com.kista.tradingcore.privacy.application.port.output.PrivacyTradePort;
import com.kista.tradingcore.privacy.domain.model.PrivacyBasePageQuery;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

// admin의 PrivacyQueryHttpAdapter가 소비하는 내부 전용 읽기 엔드포인트 — X-Internal-Token 인증
@Tag(name = "내부 API", description = "서버 간 내부 호출 전용 엔드포인트 (X-Internal-Token 인증)")
@RestController
@RequestMapping("/api/internal/privacy")
@RequiredArgsConstructor
public class PrivacyInternalQueryController {

    private final PrivacyTradePort privacyTradePort;

    @Operation(summary = "기준 매매표 조회", description = "admin 조회 전용. X-Internal-Token 필수. 모든 파라미터 선택 — 정렬 release_date DESC, id DESC, limit 생략 시 전량. cycleBoundary·yearlyReset은 종목 전체 이력 기준.")
    @GetMapping("/trade-bases")
    public List<PrivacyTradeBaseResponse> listTradeBases(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate fromReleaseDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate toReleaseDate,
            @RequestParam(defaultValue = "false") boolean sinceYearlyReset,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate cursorDate,
            @RequestParam(required = false) UUID cursorId,
            @RequestParam(required = false) Integer limit) {
        return privacyTradePort.findPageForAdmin(new PrivacyBasePageQuery(
                        fromReleaseDate, toReleaseDate, sinceYearlyReset, cursorDate, cursorId, limit))
                .stream().map(PrivacyContractMapper::toResponse).toList();
    }
}
