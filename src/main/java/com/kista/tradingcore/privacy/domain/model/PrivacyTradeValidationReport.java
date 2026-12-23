package com.kista.tradingcore.privacy.domain.model;

import java.util.List;
import java.util.stream.Collectors;

// PRIVACY 기준 매매표 검증 결과 — 저장 시 경고/차단, 장전 가드 재사용
public record PrivacyTradeValidationReport(
        List<Issue> issues
) {
    public PrivacyTradeValidationReport {
        issues = issues == null ? List.of() : List.copyOf(issues);
    }

    public boolean hasIssues() {
        return !issues.isEmpty();
    }

    public boolean hasBlockingIssues() {
        return issues.stream().anyMatch(i -> i.severity() == Severity.BLOCKING);
    }

    // 관리자 알림·로그용 — 코드 포함
    public String summary() {
        return issues.stream()
                .map(i -> "[" + i.code() + "] " + i.message())
                .collect(Collectors.joining(" | "));
    }

    // 응답 detail용 — 저장을 막은 사유만 문장으로 잇는다(코드 제외)
    public String blockingMessage() {
        return issues.stream()
                .filter(i -> i.severity() == Severity.BLOCKING)
                .map(Issue::message)
                .collect(Collectors.joining(" "));
    }

    public enum Severity {
        WARNING,
        BLOCKING
    }

    public record Issue(
            Severity severity,
            String code,
            String message
    ) {
    }
}
