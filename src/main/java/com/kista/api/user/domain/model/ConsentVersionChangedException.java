package com.kista.api.user.domain.model;

import org.jspecify.annotations.Nullable;

// 동의하려는 약관이 지금 받을 버전이 아닐 때 발생 — 409, currentVersion을 함께 내려 준다
public class ConsentVersionChangedException extends IllegalStateException {
    private final @Nullable String currentVersion; // 시행 중인 버전 — 시행 전이면 null

    public ConsentVersionChangedException(@Nullable String currentVersion) {
        super("약관이 바뀌었습니다. 새 약관을 확인해 주세요.");
        this.currentVersion = currentVersion;
    }

    public @Nullable String getCurrentVersion() { return currentVersion; }
}
