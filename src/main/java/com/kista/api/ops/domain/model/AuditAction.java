package com.kista.api.ops.domain.model;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.modulith.NamedInterface;

// 관리자 감사 액션 — 상수 이름이 audit_logs.action, targetType이 audit_logs.target_type에 그대로 저장된다.
// 저장된 이름이라 개명·삭제하지 않는다. 조회(AuditLog.action)는 enum에 없는 옛 값도 읽도록 문자열로 둔다
@Getter
@RequiredArgsConstructor
@NamedInterface("events") // AdminActionPerformedEvent를 발행하는 app·finance가 함께 쓴다
public enum AuditAction {
    USER_APPROVE("USER"),
    USER_REJECT("USER"),
    USER_ROLE_CHANGE("USER"),
    USER_DELETE("USER"),
    RUNTIME_SETTINGS_UPDATE("RUNTIME_SETTINGS"),
    STRATEGY_PAUSE("STRATEGY"),
    STRATEGY_RESUME("STRATEGY"),
    TRADE_MANUAL_CORRECTION("STRATEGY"),
    PRIVACY_BASE_CREATE("PRIVACY_TRADE_BASE"),
    PRIVACY_BASE_UPDATE("PRIVACY_TRADE_BASE"),
    PRIVACY_ORDER_ADD("PRIVACY_TRADE_BASE"), // 수정 결과로는 어느 주문이 새것인지 가릴 수 없어 대상은 기준표
    PRIVACY_ORDER_UPDATE("PRIVACY_TRADE_BASE_ORDER"),
    PRIVACY_ORDER_DELETE("PRIVACY_TRADE_BASE_ORDER"),
    STOCK_SPLIT_REGISTER("STOCK_SPLIT"),
    STOCK_SPLIT_CONFIRM("STOCK_SPLIT"),
    STOCK_SPLIT_DISMISS("STOCK_SPLIT"),
    STOCK_SPLIT_APPLY("STRATEGY"),
    STOCK_SPLIT_CASH_IN_LIEU("STRATEGY"),
    ERROR_LOG_RESOLVE("APP_ERROR_LOG"),
    SCHEDULER_TRIGGER("SCHEDULER"),
    FINANCE_SYSTEM_CATEGORY_CREATE("FINANCE_CATEGORY"),
    FINANCE_SYSTEM_CATEGORY_UPDATE("FINANCE_CATEGORY"),
    FINANCE_SYSTEM_CATEGORY_DELETE("FINANCE_CATEGORY");

    private final String targetType; // 대상 종류 — 액션마다 하나로 정해진다
}
