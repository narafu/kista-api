package com.kista.api.finance.domain.model;

// 한 사용자의 가계부 기록(거래·자산) 유무 — 등록 리마인더 판단용
public record LedgerActivity(
        boolean everRecorded,   // 내 개인 ∪ 현재 그룹 기록이 한 번이라도 있는가 — 가계부를 쓰는 사용자인가
        boolean recordedInRange // 대상 기간(이번 달)에 기록이 있는가 — 현재 그룹원의 개인 기록도 센다
) {
    // 가계부를 쓰는데 이번 달 기록이 아직 없으면 알린다
    public boolean needsReminder() {
        return everRecorded && !recordedInRange;
    }
}
