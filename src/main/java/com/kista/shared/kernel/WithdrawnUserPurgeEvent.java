package com.kista.shared.kernel;

import java.util.UUID;

// 탈퇴 30일이 지난 사용자의 개인정보 정리 — users 비식별화와 같은 트랜잭션에서 발행되고, 각 모듈이 커밋 뒤 자기 데이터를 정리한다
public record WithdrawnUserPurgeEvent(UUID userId) {}
