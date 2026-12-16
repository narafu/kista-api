package com.kista.tradingcore.trading.adapter.in.web;

import com.kista.shared.platform.web.ErrorCode;
import com.kista.shared.platform.web.ProblemDetailMappingContributor;
import com.kista.shared.platform.web.ProblemDetailMappings;
import com.kista.shared.platform.web.ProblemDetailMappings.FieldRejection;
import com.kista.shared.platform.web.ProblemDetailMappings.Mapping;
import com.kista.shared.platform.web.ProblemResponder;
import com.kista.tradingcore.matching.domain.strategy.PrivacyValuationException;
import com.kista.tradingcore.trading.domain.model.DuplicateStrategyTickerException;
import com.kista.tradingcore.trading.domain.model.FieldRejectedException;
import com.kista.tradingcore.trading.domain.model.OrderCancelException;
import com.kista.tradingcore.trading.domain.model.OrderStateConflictException;
import com.kista.tradingcore.trading.domain.model.StrategyStatusConflictException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

// trading 모듈 예외의 HTTP 응답 — 공용 advice(ProblemDetailExceptionHandler)에 기여한다.
@Component
class TradingProblemDetails implements ProblemDetailMappingContributor {

    static final String ORDER_STATE_CONFLICT_DETAIL = "주문 상태가 그사이 바뀌었습니다. 새로고침한 뒤 다시 시도하시기 바랍니다."; // 주문 상태 경합 409 detail

    @Override
    public Map<Class<? extends Exception>, Mapping> mappings() {
        return Map.of(
                OrderCancelException.class,                   new Mapping(HttpStatus.CONFLICT, "Conflict", ErrorCode.ORDER_NOT_CANCELLABLE),
                // 등록 409는 이 의미 하나뿐이라 UI 분기용 code 없이 status로 충분 — detail이 사용자 문구
                DuplicateStrategyTickerException.class,       new Mapping(HttpStatus.CONFLICT, "Conflict"),
                // 일시정지·재개·보관 409도 이 의미 하나라 code 없이 status로 충분
                StrategyStatusConflictException.class,        new Mapping(HttpStatus.CONFLICT, "Conflict"),
                // 메시지에 orderId가 실려 고정 문구 — 원문은 debug 로그
                OrderStateConflictException.class,            new Mapping(HttpStatus.CONFLICT, "Conflict", null, ORDER_STATE_CONFLICT_DETAIL),
                // matching(커널)은 웹 어댑터가 없어 그 예외를 가장 먼저 받는 trading이 매핑한다
                PrivacyValuationException.class,              new Mapping(HttpStatus.UNPROCESSABLE_CONTENT, "Unprocessable Content"));
    }

    @Override
    public Map<Class<? extends Exception>, ProblemResponder> responders() {
        // 필드를 지목한 도메인 거절 — Bean Validation 400과 같은 모양(detail 요약 + fieldErrors), 검증 POST의 fieldErrors와도 같은 {field, detail}
        return Map.of(FieldRejectedException.class, (ex, reporter) -> {
            FieldRejectedException rejected = (FieldRejectedException) ex;
            return ResponseEntity.badRequest().body(ProblemDetailMappings.fieldProblem("Invalid Request",
                    List.of(new FieldRejection(rejected.field(), rejected.getMessage()))));
        });
    }
}
