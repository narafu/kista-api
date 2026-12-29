package com.kista.api.notify.application.port.output;

import org.springframework.modulith.NamedInterface;

@NamedInterface("api")
public interface NotifyPort {
    void notifyError(Exception e);
    void notifyInfo(String message); // 스케쥴러 완료·건너뜀 등 일반 정보성 알림
}
