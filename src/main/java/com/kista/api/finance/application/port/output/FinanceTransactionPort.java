package com.kista.api.finance.application.port.output;

import com.kista.api.finance.domain.model.FinanceTransaction;
import com.kista.api.finance.domain.model.FinanceScope;
import com.kista.api.finance.domain.model.FinanceTransactionPageQuery;
import com.kista.api.finance.domain.model.FinanceTransactionPageRow;
import com.kista.api.finance.domain.model.LedgerActivity;

import java.time.LocalDate;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;

public interface FinanceTransactionPort {
    // 집계·일괄 등록 미리보기 입력 — from/to는 선택적 필터(null이면 무시), 순서는 보장하지 않는다.
    // scope.groupId()는 무그룹 유저면 null(개인 데이터만 조회).
    List<FinanceTransaction> findMyScope(FinanceScope scope, LocalDate from, LocalDate to);

    // 등록 리마인더용 기록 유무(거래·자산 합산) — 기간 무관 유무는 내 개인 ∪ 현재 그룹 기록만,
    // [from, to] 안 유무는 현재 그룹 활성 멤버의 개인 기록까지 본다("그룹 내 누구든 등록했으면 스킵"). 한 쿼리(EXISTS)로 조회
    LedgerActivity ledgerActivity(FinanceScope scope, LocalDate from, LocalDate to);

    // keyset 페이지 조회 — query.limit건까지 정렬 순서대로 반환
    List<FinanceTransactionPageRow> findPage(FinanceTransactionPageQuery query);

    Optional<FinanceTransaction> findById(UUID id);

    default FinanceTransaction findByIdOrThrow(UUID id) {
        return findById(id).orElseThrow(
                () -> new NoSuchElementException("거래내역을 찾을 수 없습니다: " + id));
    }

    FinanceTransaction save(FinanceTransaction transaction);
    Optional<FinanceTransaction> findIncludingDeleted(UUID id); // 삭제 실행 취소용 — 삭제된 행도 조회
    void restore(UUID id);  // 삭제 실행 취소
    void softDelete(UUID id);
    void softDeleteByUserId(UUID userId); // 회원 탈퇴 시 내가 입력한 거래만

    void purgeByUserId(UUID userId); // 탈퇴 30일 뒤 — 그 사람이 입력했고 이미 소프트 삭제된 행만 하드 삭제
}
