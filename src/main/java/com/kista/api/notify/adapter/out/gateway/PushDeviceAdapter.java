package com.kista.api.notify.adapter.out.gateway;

import com.kista.api.notify.adapter.out.persistence.FcmDeviceTokenStore;
import com.kista.api.user.application.port.output.PushDevicePort;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.Set;
import java.util.UUID;

// user의 PushDevicePort 구현 — 기기 등록(토큰·FID)은 notify가 소유한다
@Component
@RequiredArgsConstructor
class PushDeviceAdapter implements PushDevicePort {

    private final FcmDeviceTokenStore deviceTokenStore; // 기기 등록 저장소

    @Override
    public Set<UUID> findUserIdsWithDevice(Collection<UUID> userIds) {
        return deviceTokenStore.findUserIdsWithDevice(userIds);
    }
}
