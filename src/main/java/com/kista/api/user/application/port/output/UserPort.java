package com.kista.api.user.application.port.output;

import com.kista.api.user.domain.model.User;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;
import com.kista.api.user.domain.model.UserRole;
import com.kista.api.user.domain.model.UserStatus;

public interface UserPort {
    Optional<User> findById(UUID id);
    Optional<User> findByKakaoId(String kakaoId);

    // AccountPort.findByIdOrThrow 패턴과 동일
    default User findByIdOrThrow(UUID id) {
        return findById(id).orElseThrow(() -> new NoSuchElementException("사용자를 찾을 수 없습니다: " + id));
    }
    User save(User user);
    List<User> findAllByStatus(UserStatus status); // 상태별 사용자 목록 (관리자용)
    List<UUID> findIdsByStatus(UserStatus status); // 상태별 사용자 id 목록 — 전 사용자 순회 후 개별 처리하는 소비자용(엔티티 전체 로드 회피)
    Map<UserStatus, Long> countGroupByStatus(); // 상태별 사용자 수 단일 GROUP BY 집계 (관리자 통계용)
    long lockAndCountActiveAdmins(); // 승인된 관리자 수 — 관리자 행을 잠가(FOR UPDATE) 마지막 관리자 판정을 직렬화한다
    void delete(UUID id); // 사용자 삭제 (관리자용)
    void recordAccess(UUID id, Instant at); // 마지막 접속 시각만 바꾼다 — 없거나 탈퇴한 사용자면 아무것도 하지 않는다
}
