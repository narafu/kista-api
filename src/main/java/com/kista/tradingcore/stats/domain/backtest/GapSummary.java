package com.kista.tradingcore.stats.domain.backtest;

import java.time.LocalDate;
import java.util.List;

// 이어지는 날짜 구간에 반복되는 사건(매수 예산 거절·기준 매매표 결측·DCA 데이터 결측)을 경고 1건으로 요약하는 커서
// 하루 단위 경고가 수백 줄로 불어나지 않게 한다. 구간이 끊기는 날(flush) 또는 루프가 끝날 때 한 줄을 남기고 비운다
final class GapSummary {

    // 구간 한 줄 문구 — from·to는 처음·마지막 기록 날짜, count는 기록 횟수(날짜 수 또는 규칙 × 날짜 수)
    @FunctionalInterface
    interface Message {
        String of(LocalDate from, LocalDate to, int count);
    }

    private final Message message;
    private LocalDate from;  // 진행 중인 구간의 첫 기록 날짜 (없으면 null)
    private LocalDate to;    // 진행 중인 구간의 마지막 기록 날짜
    private int count;       // 진행 중인 구간의 기록 횟수

    GapSummary(Message message) {
        this.message = message;
    }

    // 사건 1건을 진행 중인 구간에 더한다
    void record(LocalDate date) {
        if (from == null) from = date;
        to = date;
        count++;
    }

    // 진행 중인 구간이 있으면 한 줄로 남기고 비운다
    void flush(List<String> warnings) {
        if (from == null) return;
        warnings.add(message.of(from, to, count));
        from = null;
        to = null;
        count = 0;
    }
}
