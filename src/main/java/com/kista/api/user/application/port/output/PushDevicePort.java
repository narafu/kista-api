package com.kista.api.user.application.port.output;

import org.springframework.modulith.NamedInterface;

import java.util.Collection;
import java.util.Set;
import java.util.UUID;

// 푸시를 받을 기기가 있는지 — 기기 등록은 notify 소유라 notify가 구현한다
@NamedInterface("api")
public interface PushDevicePort {

    // userIds 중 등록된 기기가 1대 이상인 회원
    Set<UUID> findUserIdsWithDevice(Collection<UUID> userIds);
}
