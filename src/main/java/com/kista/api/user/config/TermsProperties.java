package com.kista.api.user.config;

import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

// 약관 버전 목록 — 비었거나 모두 시행 전이면 동의 기능이 꺼진다
@ConfigurationProperties(prefix = "terms")
public record TermsProperties(
        @DefaultValue List<Version> versions,     // 시행 시각 오름차순. 시행한 버전은 지우지 않는다(기한 계산에 쓴다)
        @DefaultValue("30d") Duration gracePeriod // 기존 회원이 동의를 미룰 수 있는 기간 — 시행 시각부터
) {
    private static final int VERSION_MAX = 20; // user_consents.terms_version 길이

    public record Version(String version, Instant effectiveAt) {}

    // 잘못된 목록은 기동에서 막는다 — 순서나 이름이 틀리면 엉뚱한 회원이 차단된다
    public TermsProperties {
        versions = List.copyOf(versions);
        Set<String> names = new HashSet<>();
        Instant previous = Instant.MIN;
        for (Version v : versions) {
            if (v.version() == null || v.version().isBlank() || v.version().length() > VERSION_MAX || !names.add(v.version())) {
                throw new IllegalArgumentException("terms.versions의 version이 비었거나 너무 길거나 중복됩니다.");
            }
            if (v.effectiveAt() == null || !v.effectiveAt().isAfter(previous)) {
                throw new IllegalArgumentException("terms.versions는 effective-at 오름차순이어야 합니다.");
            }
            previous = v.effectiveAt();
        }
    }

    // 시행 중인 버전들 — 마지막이 현재 버전
    public List<Version> effective(Instant now) {
        return versions.stream().filter(v -> !v.effectiveAt().isAfter(now)).toList();
    }

    // 현재 버전 — 시행 전이면 null
    public @Nullable String currentVersion(Instant now) {
        List<Version> effective = effective(now);
        return effective.isEmpty() ? null : effective.getLast().version();
    }
}
