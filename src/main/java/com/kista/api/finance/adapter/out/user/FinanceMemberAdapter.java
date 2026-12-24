package com.kista.api.finance.adapter.out.user;

import com.kista.api.user.domain.model.UserStatus;
import com.kista.api.user.application.port.output.UserPort;
import com.kista.api.user.application.port.output.UserSummaryPort;
import com.kista.api.user.domain.model.UserSummary;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

// finance → user 의존의 유일한 지점 — user 모듈의 사용자 정보가 더 필요하면 여기에 메서드를 추가한다
@Component
@RequiredArgsConstructor
public class FinanceMemberAdapter {

    private final UserPort userPort;               // ACTIVE 사용자 id 조회
    private final UserSummaryPort userSummaryPort; // 닉네임 조회용 읽기 투영

    // ACTIVE 상태 사용자 id 목록 — 리마인더 순회용
    public List<UUID> activeMemberIds() {
        return userPort.findIdsByStatus(UserStatus.ACTIVE);
    }

    // 사용자 닉네임 — 탈퇴 등으로 사용자가 없으면 empty
    public Optional<String> nicknameOf(UUID userId) {
        return userSummaryPort.findById(userId).map(UserSummary::nickname);
    }

    // 사용자가 남아 있는지 — 탈퇴(소프트 삭제)했으면 false
    public boolean exists(UUID userId) {
        return userSummaryPort.findById(userId).isPresent();
    }
}
