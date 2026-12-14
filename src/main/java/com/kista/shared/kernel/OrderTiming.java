package com.kista.shared.kernel;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

// 주문 접수 시점 — admin·trading·matching이 공유하는 순수 값(outbound-zero)
@Getter
@RequiredArgsConstructor
public enum OrderTiming {
    AT_CLOSE("장마감 30분 전 접수"),   // 마감 배치(실제 마감 30분 전)에 접수 — 기본값
    AT_OPEN("개장 선접수");    // 개장 시점(22:30 KST)에 선접수

    private final String label; // 한국어 표시 이름 (메타 orderTimings)
}
