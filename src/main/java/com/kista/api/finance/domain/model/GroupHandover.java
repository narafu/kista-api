package com.kista.api.finance.domain.model;

import java.util.UUID;

// 그룹 구조 데이터(카테고리·공유 계좌·예산) 인계 — 탈퇴자가 만든 것을 그 그룹의 현재 OWNER에게 넘긴다
public record GroupHandover(
        UUID groupId,
        UUID fromUserId, // 탈퇴자
        UUID toUserId    // 그 그룹의 현재 OWNER
) {}
