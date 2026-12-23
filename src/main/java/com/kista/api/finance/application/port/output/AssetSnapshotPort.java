package com.kista.api.finance.application.port.output;

import com.kista.api.finance.domain.model.AssetSnapshot;
import com.kista.api.finance.domain.model.FinanceScope;

import java.time.LocalDate;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;

public interface AssetSnapshotPort {
    // from/to/filterUserId는 선택적 필터 — null이면 무시. entryDate 최신순. scope.groupId()는 무그룹 유저면 null.
    List<AssetSnapshot> findMyScope(FinanceScope scope, LocalDate from, LocalDate to, UUID filterUserId);

    Optional<AssetSnapshot> findById(UUID id);

    default AssetSnapshot findByIdOrThrow(UUID id) {
        return findById(id).orElseThrow(
                () -> new NoSuchElementException("자산 기록을 찾을 수 없습니다: " + id));
    }

    AssetSnapshot save(AssetSnapshot snapshot);
    // 계좌에 연결된 활성 자산 기록이 요청자 범위(내 개인 ∪ 현재 그룹, scope.groupId() null이면 개인만) 안에 있는가 — 계좌 삭제 검사.
    // 범위 밖 연결(그룹을 떠난 사람의 개인 기록이 그룹 계좌를, 그룹 기록이 떠난 사람의 개인 계좌를 가리키는 것)은 요청자가 보지도
    // 풀지도 못하므로 막지 않는다 — 계좌는 소프트 삭제라 그 기록은 계좌 이름을 그대로 보여 준다
    boolean existsVisibleByAccountId(UUID accountId, FinanceScope scope);
    boolean existsInGroupByAccountId(UUID accountId, UUID groupId); // 그 그룹의 활성 기록에 연결된 계좌인가 — 이어 등록 검사
    Optional<AssetSnapshot> findIncludingDeleted(UUID id); // 삭제 실행 취소용 — 삭제된 행도 조회
    void restore(UUID id);  // 삭제 실행 취소
    void softDelete(UUID id);
    void softDeleteByUserId(UUID userId); // 회원 탈퇴 시 내가 입력한 스냅샷만
}
