package com.kista.api.market.adapter.in.web;

import com.kista.api.market.adapter.in.web.dto.FearGreedResponse;
import com.kista.api.market.application.service.FearGreedQueryService;
import com.kista.api.market.domain.model.FearGreedSnapshot;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.concurrent.TimeUnit;

@Tag(name = "공포탐욕지수", description = "CNN·크립토 Fear & Greed Index 조회")
@RestController
@RequestMapping("/api/market")
@RequiredArgsConstructor
public class FearGreedController {

    private static final String SOURCE_CRYPTO = "CRYPTO";
    private static final CacheControl FEAR_GREED_CACHE = CacheControl.maxAge(10, TimeUnit.MINUTES).cachePublic();

    private final FearGreedQueryService fearGreedQueryService;

    @Operation(summary = "CNN·크립토 공포탐욕지수 조회 (현재값 + 추이)")
    @ApiResponse(responseCode = "200", description = "조회 성공")
    @GetMapping("/fear-greed")
    public ResponseEntity<FearGreedResponse> getFearGreed(
            @Parameter(description = "조회 기간(일, 1~365). 0=전체(주 단위 축약 — KST ISO 주별 마지막 값 1건)", example = "200") @RequestParam(defaultValue = "200") int days) {
        // 두 소스를 각각 조회해 번들 응답으로 조립
        FearGreedResponse response = FearGreedResponse.from(
                fearGreedQueryService.getRecent(FearGreedSnapshot.SOURCE_CNN, days),
                fearGreedQueryService.getRecent(SOURCE_CRYPTO, days));
        // crypto 조회 실패로 빈 응답이면 공개 캐시하지 않는다(오래된 최신값 경우는 대상 아님)
        ResponseEntity.BodyBuilder ok = ResponseEntity.ok();
        if (response.crypto().current() != null) {
            ok.cacheControl(FEAR_GREED_CACHE);
        }
        return ok.body(response);
    }
}
