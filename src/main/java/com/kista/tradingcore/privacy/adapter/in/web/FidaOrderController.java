package com.kista.tradingcore.privacy.adapter.in.web;

import com.kista.shared.contract.privacy.FidaOrderRequest;
import com.kista.shared.contract.privacy.FidaOrderResponse;
import com.kista.tradingcore.privacy.domain.model.PrivacyTradeSaveResult;
import com.kista.tradingcore.privacy.application.service.PrivacyService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@Tag(name = "내부 API", description = "서버 간 내부 호출 전용 엔드포인트 (X-Internal-Token 인증)")
@RestController
@RequestMapping("/api/internal")
@RequiredArgsConstructor
public class FidaOrderController {

    private final PrivacyService privacy;

    @Operation(summary = "FIDA 주문 실행", description = "FIDA 계좌로 즉시 지정가 매매 주문 접수. X-Internal-Token 헤더 필수.")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "신규 저장 성공"),
            @ApiResponse(responseCode = "200", description = "기존 동일 데이터 존재 — 멱등 처리"),
            @ApiResponse(responseCode = "400", description = "잘못된 요청"),
            @ApiResponse(responseCode = "401", description = "내부 토큰 인증 실패"),
            @ApiResponse(responseCode = "409", description = "같은 날짜/종목에 내용이 다른 데이터 존재")
    })
    @PostMapping("/fida-orders")
    public ResponseEntity<FidaOrderResponse> placeFidaOrder(@RequestBody @Valid FidaOrderRequest request) {
        // 요청 contract를 서비스가 변환·실행, 응답은 요청 echo + 저장된 ID
        PrivacyTradeSaveResult result = privacy.executeFidaOrder(request);
        FidaOrderResponse body = toResponse(result.id(), request);
        return result.created()
                ? ResponseEntity.status(HttpStatus.CREATED).body(body)
                : ResponseEntity.ok(body);
    }

    // FIDA 수신 요청 echo 응답 — 저장된 마스터 ID + 요청 값 그대로
    private static FidaOrderResponse toResponse(UUID id, FidaOrderRequest r) {
        List<FidaOrderResponse.OrderItem> orders = r.orders() == null ? List.of() : r.orders().stream()
                .map(o -> new FidaOrderResponse.OrderItem(o.direction().name(), o.orderType().name(), o.quantity(), o.price()))
                .toList();
        return new FidaOrderResponse(id, r.releaseDate(), r.ticker(), r.currentCycleStart(),
                r.currentCycleRealizedPnl(), r.avgPrice(), r.holdings(), orders);
    }
}
