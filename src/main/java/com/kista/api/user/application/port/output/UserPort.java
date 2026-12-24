package com.kista.api.user.application.port.output;

import com.kista.api.user.domain.model.User;
import com.kista.api.user.domain.model.UserConsent;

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
    Map<UserStatus, Long> countGroupByStatus(); // 상태별 사용자 수 단일 GROUP BY 집계 (관리자 통계용, 동의 전 신규 제외)
    long lockAndCountActiveAdmins(); // 승인된 관리자 수 — 관리자 행을 잠가(FOR UPDATE) 마지막 관리자 판정을 직렬화한다
    void delete(UUID id); // 사용자 삭제 (관리자용)

    // before 전에 탈퇴했고 아직 비식별화하지 않은 사용자 — 먼저 탈퇴한 순
    List<UUID> findWithdrawnBefore(Instant before);

    // 탈퇴 사용자의 개인정보(카카오 ID·닉네임·텔레그램 정보)를 비운다 — 행은 남긴다. 활성 사용자는 바꾸지 않고 false를 돌려준다
    boolean anonymizeWithdrawn(UUID id);

    // 사용자 행을 트랜잭션 끝까지 잠근다 — 없거나 탈퇴했으면 false. 잠근 뒤에 읽어야 최신 값이다
    boolean lock(UUID id);

    // 동의 전 신규의 가입 신청을 마친다 — 동의 전 신규가 아니면 바꾸지 않고 false
    boolean completeSignup(UUID id, UserStatus status);

    // before 전에 가입하고 아직 동의하지 않은 신규(관리자 제외) — 오래된 순
    List<UUID> findSignupPendingBefore(Instant before);

    // 동의 전 신규를 하드 삭제한다 — 동의 전 신규가 아니면 지우지 않고 false
    boolean deleteSignupPending(UUID id);

    List<UserConsent> findConsents(UUID userId); // 사용자의 동의 기록 전부
    void saveConsents(List<UserConsent> consents);
    void deleteConsents(UUID userId); // 탈퇴 30일 정리용
}
