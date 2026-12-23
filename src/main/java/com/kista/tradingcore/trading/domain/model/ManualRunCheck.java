package com.kista.tradingcore.trading.domain.model;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.modulith.NamedInterface;

import java.time.LocalDate;

// 개장·마감 수동 실행을 지금 받을 수 있는지 — 응답용 사전 판정이다. 실행 스레드가 직전에 다시 판정하므로 받은 뒤에도 실행되지 않을 수 있다
@NamedInterface("api")
public record ManualRunCheck(
        @Nullable RejectReason rejectReason,        // 거절 사유 — null이면 접수
        LocalDate tradeDate,                        // 창이 열린(없으면 가장 가까운) 거래일. 세션을 모르면 오늘(KST)
        TradingBatchStep.@Nullable Window window    // 그 거래일의 수동 실행 창 — 휴장·세션 조회 실패면 null
) {
    @Getter
    @RequiredArgsConstructor
    @NamedInterface("api")
    public enum RejectReason {
        HOLIDAY("오늘과 내일은 휴장일입니다"),                          // 오늘·내일 거래일에 세션이 없음
        OUTSIDE_WINDOW("지금은 실행할 수 있는 시간이 아닙니다"),           // 수동 실행 창 밖
        ALREADY_RUNNING("이미 실행 중이거나 앞선 실행의 잠금이 아직 남아 있습니다"), // 접수 락이 잡혀 있음(끝난 실행은 바로 풀고, 비정상 종료한 실행의 락만 TTL까지 남는다)
        REPORT_PENDING("마감 접수가 끝나 체결 리포트를 기다리는 중입니다"),   // 판정표 M3
        CALENDAR_UNAVAILABLE("시장 일정을 확인하지 못했습니다");          // 세션 미적재·조회 실패

        private final String label; // 한국어 안내 문구 (메타 번들)
    }
}
