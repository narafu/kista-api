package com.kista.api.ops.application.service;

import com.kista.api.ops.adapter.out.persistence.audit.AuditLogStore;
import com.kista.api.ops.domain.model.AuditAction;
import com.kista.api.ops.domain.model.SplitApplyRequest;
import com.kista.api.ops.domain.model.StockSplitConfirmRequest;
import com.kista.api.ops.domain.model.StockSplitRegisterRequest;
import com.kista.tradingcore.trading.application.service.StockSplitService;
import com.kista.tradingcore.trading.domain.model.SplitApplicationView;
import com.kista.tradingcore.trading.domain.model.SplitConversion;
import com.kista.tradingcore.trading.domain.model.SplitValues;
import com.kista.tradingcore.trading.domain.model.StockSplit;
import com.kista.tradingcore.trading.domain.model.StockSplitSummary;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

// 관리자 주식분할 처리 — 실제 로직은 trading-core StockSplitService, 여기는 요청 전달 + 감사 로그.
// 쓰기는 감사 기록과 한 트랜잭션이라 감사가 실패하면 원장도 되돌아간다. 시세 보정(HTTP)은 trading-core가 커밋 뒤로 미룬다.
// 조회는 증권사 HTTP가 있어 트랜잭션을 걸지 않는다 — 그래서 클래스가 아니라 메서드에 건다
@Service
@RequiredArgsConstructor
public class AdminStockSplitService {

    private final StockSplitService stockSplitService; // 분할 처리(trading-core)
    private final AuditLogStore auditLogStore;

    public List<StockSplitSummary> list() {
        return stockSplitService.list();
    }

    public List<SplitApplicationView> applications(UUID splitId) {
        return stockSplitService.applications(splitId);
    }

    @Transactional
    public StockSplitSummary register(UUID adminId, StockSplitRegisterRequest request) {
        StockSplit split = stockSplitService.register(adminId, request.toCommand());
        auditLogStore.log(adminId, AuditAction.STOCK_SPLIT_REGISTER, split.id(), auditSplit(split));
        return stockSplitService.summarize(split);
    }

    @Transactional
    public StockSplitSummary confirm(UUID adminId, UUID splitId, StockSplitConfirmRequest request) {
        StockSplit before = stockSplitService.lock(splitId); // 실제로 덮어쓰는 값을 감사에 남긴다
        StockSplit split = stockSplitService.confirm(adminId, splitId, request.toCommand());
        auditLogStore.log(adminId, AuditAction.STOCK_SPLIT_CONFIRM, splitId, auditDecision(before, split));
        return stockSplitService.summarize(split);
    }

    @Transactional
    public StockSplitSummary dismiss(UUID adminId, UUID splitId) {
        StockSplit before = stockSplitService.lock(splitId);
        StockSplit split = stockSplitService.dismiss(adminId, splitId);
        auditLogStore.log(adminId, AuditAction.STOCK_SPLIT_DISMISS, splitId, auditDecision(before, split));
        return stockSplitService.summarize(split);
    }

    // apply보다 먼저 사이클·포지션을 읽지 않는다 — 읽어 두면 잠근 뒤에도 옛 값으로 판정한다
    @Transactional
    public SplitApplicationView apply(UUID adminId, UUID splitId, SplitApplyRequest request) {
        SplitApplicationView view = stockSplitService.apply(adminId, splitId, request.toCommand());
        Map<String, Object> payload = auditApplication(view);
        payload.put("before", auditValues(view.before()));
        if (view.computedAtApply() != null) payload.put("computed", auditComputed(view.computedAtApply())); // 계산할 수 없었으면 없다
        payload.put("applied", auditValues(view.applied()));
        payload.put("closedTradeDates", view.closedTradeDates().stream().map(LocalDate::toString).toList());
        putIfPresent(payload, "reason", request.reason());
        auditLogStore.log(adminId, AuditAction.STOCK_SPLIT_APPLY, view.strategy().id(), payload);
        return view;
    }

    @Transactional
    public SplitApplicationView recordCashInLieu(UUID adminId, UUID splitId, UUID strategyId, BigDecimal amount) {
        SplitApplicationView view = stockSplitService.recordCashInLieu(adminId, splitId, strategyId, amount);
        auditLogStore.log(adminId, AuditAction.STOCK_SPLIT_CASH_IN_LIEU, strategyId, auditApplication(view));
        return view;
    }

    // ── 감사 기록 ── 선택값은 있을 때만 담는다

    private static Map<String, Object> auditSplit(StockSplit split) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("ticker", split.ticker().name());
        entry.put("exDate", split.exDate().toString());
        if (split.ratio() != null) {
            entry.put("fromQuantity", split.ratio().from());
            entry.put("toQuantity", split.ratio().to());
        }
        return entry;
    }

    // 확정·해제 — 덮어쓴 날짜·비율·출처·상태를 함께 남긴다
    private static Map<String, Object> auditDecision(StockSplit before, StockSplit after) {
        Map<String, Object> previous = auditSplit(before);
        previous.put("source", before.source().name());
        previous.put("status", before.status().name());
        Map<String, Object> entry = auditSplit(after);
        entry.put("before", previous);
        return entry;
    }

    // 전략 대상 기록의 공통 부분 — 계좌는 id만 남긴다
    private static Map<String, Object> auditApplication(SplitApplicationView view) {
        Map<String, Object> entry = auditSplit(view.split());
        entry.put("splitId", view.split().id().toString());
        entry.put("userId", view.account().userId().toString());
        entry.put("accountId", view.account().id().toString());
        putIfPresent(entry, "cashInLieu", view.application().cashInLieu());
        return entry;
    }

    private static Map<String, Object> auditValues(SplitValues values) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("holdings", values.holdings());
        putIfPresent(entry, "avgPrice", values.avgPrice());
        putIfPresent(entry, "closingPrice", values.closingPrice());
        return entry;
    }

    private static Map<String, Object> auditComputed(SplitConversion computed) {
        Map<String, Object> entry = auditValues(new SplitValues(computed.holdings(), computed.avgPrice(), computed.closingPrice()));
        entry.put("fraction", computed.fraction());
        return entry;
    }

    private static void putIfPresent(Map<String, Object> entry, String key, @Nullable Object value) {
        if (value != null) entry.put(key, value);
    }
}
