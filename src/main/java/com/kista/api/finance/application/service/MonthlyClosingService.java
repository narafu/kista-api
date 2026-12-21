package com.kista.api.finance.application.service;

import com.kista.api.finance.domain.model.FinanceScope;
import com.kista.api.finance.domain.model.MonthlyClosing;
import com.kista.api.finance.application.port.output.FinanceGroupPort;
import com.kista.api.finance.application.port.output.MonthlyClosingPort;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

// 구 AssetMonthlyCheckService 대체 — 자산뿐 아니라 재무 전 영역(수입/소비/저축/자산)의 월 마감을 덮는다.
@Service
@RequiredArgsConstructor
@Transactional
public class MonthlyClosingService {

    private static final DateTimeFormatter MONTH_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM");

    private final MonthlyClosingPort monthlyClosingPort;
    private final FinanceGroupPort financeGroupPort;

    // 월마다 한 행 — 내 개인 마감 행과 현재 그룹 마감 행 중 하나라도 완료면 그 달은 완료로 보인다
    // (MonthlyClosingGuard가 그룹 소속 사용자의 개인 기록을 판정하는 규칙과 같다. ui는 이 목록으로 폼을 미리 잠근다).
    // 완료인 행을 고르고, 완료 여부가 같으면 그룹 행(지금 마감을 바꾸면 바뀌는 행)을 고른다.
    @Transactional(readOnly = true)
    public List<MonthlyClosing> list(UUID userId) {
        FinanceScope scope = FinanceAccessSupport.scopeOf(userId, financeGroupPort);
        Map<String, MonthlyClosing> byMonth = new LinkedHashMap<>();
        for (MonthlyClosing row : monthlyClosingPort.findActiveScope(userId, scope.groupId())) {
            byMonth.merge(row.month(), row, MonthlyClosingService::representative);
        }
        return List.copyOf(byMonth.values());
    }

    private static MonthlyClosing representative(MonthlyClosing a, MonthlyClosing b) {
        if (a.completed() != b.completed()) {
            return a.completed() ? a : b;
        }
        return a.groupId() != null ? a : b;
    }

    public MonthlyClosing setCompleted(UUID userId, String month, boolean completed) {
        FinanceScope scope = FinanceAccessSupport.scopeOf(userId, financeGroupPort);
        // 형식·범위(월 01~12) 동시 검증 — 실패 시 DateTimeParseException → ProblemDetailExceptionHandler가 400으로 매핑
        YearMonth.parse(month, MONTH_FORMATTER);
        // 그룹 소속 사용자의 마감 해제는 그룹에 들어오기 전에 해 둔 내 개인 마감도 함께 푼다 — 개인 기록은 둘 중
        // 하나라도 완료면 마감이라, 그룹 행만 풀면 목록에서 그 달이 계속 완료로 보이고 풀 방법이 없다
        if (!completed && scope.groupId() != null && monthlyClosingPort.isMonthClosed(null, userId, month)) {
            monthlyClosingPort.upsert(null, userId, month, false);
        }
        // userId는 영구 소유자 축 — 마감 해제해도 null로 되돌리지 않고 항상 실제 userId를 넘긴다.
        // 현재 그룹이 있으면 그룹 마감, 없으면 개인 마감이 된다.
        return monthlyClosingPort.upsert(scope.groupId(), userId, month, completed);
    }
}
