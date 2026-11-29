package com.kista.shared.platform.page;

import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.UUID;

// created_at DESC, id DESC 정렬 목록의 keyset 커서 값 — 불투명 커서(createdAt|id)와 상호 변환
public record InstantKeyset(
        Instant createdAt, // 커서 행의 created_at
        UUID id            // 커서 행의 id
) {

    // 커서 문자열 → 값, null이면 첫 페이지 — 형식 오류는 IAE
    public static @Nullable InstantKeyset decode(@Nullable String cursor) {
        if (cursor == null) {
            return null;
        }
        return KeysetCursor.decode(cursor, 2, p -> new InstantKeyset(Instant.parse(p.getFirst()), UUID.fromString(p.getLast())));
    }

    // 마지막 행 값으로 다음 페이지 커서 생성
    public static String encode(Instant createdAt, UUID id) {
        return KeysetCursor.encode(createdAt.toString(), id.toString());
    }
}
