package com.kista.api.finance.domain.model;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

import java.time.Instant;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.modulith.NamedInterface;

// 3-state 소유축: system(userId·groupId 둘 다 null, 전 사용자 읽기전용) /
// personal(userId 있음, groupId null, 본인만) / group(groupId 있음, 그룹 전원)
public record FinanceCategory(
        UUID id,           // PK
        UUID groupId,      // FK → finance_groups.id, null이면 시스템 또는 개인 카테고리
        UUID parentId,     // FK → 자기참조, L1이면 null
        UUID userId,       // FK → users.id, 시스템 카테고리는 null
        Type type,         // 생성 후 불변
        String name,
        int sortOrder,
        Instant createdAt  // DB created_at, 신규 등록 시 null
) implements GroupShareable<FinanceCategory> {
    // 대출 L1 고정 UUID (V13 시드값과 동일) — 순자산/총부채 집계의 유일한 부채 판별자.
    // 구 AssetCategory.LOAN의 후계값.
    public static final UUID SYSTEM_LOAN_ID = UUID.fromString("f1000000-0000-4000-8000-000000000404");

    // 자산 L1 고정 표시 순서: 투자·예적금·대출·부동산 (V13 시드 UUID). 집계 응답의 카테고리 순서 SSOT.
    public static final List<UUID> ASSET_L1_DISPLAY_ORDER = List.of(
            UUID.fromString("f1000000-0000-4000-8000-000000000403"),
            UUID.fromString("f1000000-0000-4000-8000-000000000401"),
            SYSTEM_LOAN_ID,
            UUID.fromString("f1000000-0000-4000-8000-000000000402"));

    // rootId 자신과 parentId 사슬로 이어진 모든 후손 id (임의 depth) — rootId가 목록에 없어도 자신은 포함
    public static Set<UUID> subtreeIds(Collection<FinanceCategory> categories, UUID rootId) {
        Set<UUID> ids = new HashSet<>();
        ids.add(rootId);
        // 새 후손이 더 안 잡힐 때까지 반복해 깊이와 무관하게 확장한다
        boolean grown = true;
        while (grown) {
            grown = false;
            for (FinanceCategory c : categories) {
                if (c.parentId() != null && ids.contains(c.parentId()) && ids.add(c.id())) {
                    grown = true;
                }
            }
        }
        return ids;
    }

    public boolean isSystem() {
        return userId == null;
    }

    // 같은 장부 소유인가 — 둘 다 시스템, 같은 그룹, 또는 같은 사람의 개인 카테고리
    public boolean sameLedgerAs(FinanceCategory other) {
        return Objects.equals(groupId, other.groupId) && (groupId != null || Objects.equals(userId, other.userId));
    }

    // 이 카테고리 아래에 (childUserId, childGroupId) 소유 하위를 둘 수 있는가 — 하위 트리는 부모와 같은 장부다.
    // 시스템 부모 아래는 누구의 하위든, 그룹 부모 아래는 그 그룹 하위만, 개인 부모 아래는 그 사람의 개인 하위만.
    // 다른 장부의 하위가 섞이면 공유 해제·삭제가 남의 카테고리를 함께 바꾸거나 트리 고아를 만든다.
    public boolean canParent(UUID childUserId, UUID childGroupId) {
        if (isSystem()) {
            return true;
        }
        return groupId != null ? groupId.equals(childGroupId) : childGroupId == null && userId.equals(childUserId);
    }

    @Override
    public String kindLabel() {
        return "카테고리";
    }

    @Getter
    @RequiredArgsConstructor
    @NamedInterface("api")
    public enum Type {
        INCOME("수입", 1),
        EXPENSE("소비", -1),
        SAVING("저축", -1), // 가처분 현금에서 나가지만 소비는 아니므로 별도 타입
        ASSET("자산", 0);   // 거래 부호 미사용 — finance_transactions이 아닌 finance_asset_snapshots 전용 타입

        private final String label; // 한국어 표시명
        private final int sign;     // finance_transactions.amount 부호 SSOT (순현금흐름 = Σ amount × type.sign)
    }

    @Override
    public FinanceCategory withGroupId(UUID groupId) {
        return new FinanceCategory(id, groupId, parentId, userId, type, name, sortOrder, createdAt);
    }

    // 수정: 이름·정렬 순서만 바꾼 사본. type·parentId는 생성 후 불변이라 커맨드에 값이 실려와도 무시한다
    public FinanceCategory with(FinanceCategoryCommand command) {
        return new FinanceCategory(id, groupId, parentId, userId, type, command.name(), command.sortOrder(), createdAt);
    }

    // 같은 장부·같은 부모 아래 카테고리명 중복 — uq_finance_categories_*_parent_name 위반을 FinanceCategoryStore가 이 예외로 변환.
    // 공유 전환·해제는 옮길 하위 트리 전체를 미리 검사해 겹친 이름들을 담는다
    public static class DuplicateNameException extends RuntimeException {
        public DuplicateNameException(String names) {
            super("이미 같은 이름의 카테고리가 있습니다: " + names);
        }
    }

    // 하위 트리에 다른 장부(또는 공유 해제 뒤 다른 사람 소유가 될) 카테고리가 섞여 있어 한꺼번에 바꿀 수 없음 — 409.
    // 하위 소유 강제(canParent) 이전에 만든 데이터이거나, 부모를 두고 하위만 공유 전환·해제하려 할 때 생긴다
    public static class SubtreeConflictException extends RuntimeException {
        public SubtreeConflictException(String message) {
            super(message);
        }
    }
}
