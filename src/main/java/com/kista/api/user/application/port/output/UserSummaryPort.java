package com.kista.api.user.application.port.output;

import com.kista.api.user.domain.model.UserSummary;
import com.kista.shared.platform.page.InstantKeyset;
import com.kista.shared.platform.time.KstDateRange;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import com.kista.api.user.domain.model.UserStatus;
import org.springframework.modulith.NamedInterface;

@NamedInterface("api")
public interface UserSummaryPort {
    // 전체 사용자 요약 목록(관리자 화면용 읽기 투영)
    List<UserSummary> findAll();
    // 상태·가입일 필터 keyset 조회 (created_at DESC, id DESC) — status null이면 전체, limit은 hasMore 판정용 size+1
    List<UserSummary> findPage(@Nullable UserStatus status, KstDateRange range, @Nullable InstantKeyset after, int limit);
    // 단건 사용자 요약 — 없으면 empty
    Optional<UserSummary> findById(UUID userId);
}
