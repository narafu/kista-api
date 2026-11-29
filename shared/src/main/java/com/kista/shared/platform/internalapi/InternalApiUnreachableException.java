package com.kista.shared.platform.internalapi;

import org.springframework.web.client.ResourceAccessException;

import java.io.IOException;

// 내부 API 연결 단계 실패(거부·DNS·연결 타임아웃) — 요청이 worker에 도달하지 않았음이 확실한 경우만.
// ResourceAccessException을 상속해 기존 catch (RestClientException) 폴백 경로는 그대로 동작한다
public class InternalApiUnreachableException extends ResourceAccessException {

    public InternalApiUnreachableException(String msg, IOException cause) {
        super(msg, cause);
    }
}
