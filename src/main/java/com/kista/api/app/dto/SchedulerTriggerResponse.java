package com.kista.api.app.dto;

import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.trading.domain.model.ManualRunCheck;
import com.kista.tradingcore.trading.domain.model.ManualRunCheck.RejectReason;
import com.kista.tradingcore.trading.domain.model.TradingBatchStep.Window;
import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.Nullable;

import java.time.LocalDate;
import java.time.OffsetDateTime;

public record SchedulerTriggerResponse(
        @Schema(description = "실행 접수 여부. true여도 실행 직전 재판정에서 멈출 수 있고, 그때는 관리자 알림이 간다")
        boolean accepted,
        @Schema(description = "거절 사유 코드 — 문구는 메타 manualRunRejectReasons. 접수하면 null")
        @Nullable RejectReason reasonCode,
        @Schema(description = "판정 대상 거래일(KST). 세션이 없거나 읽지 못하면 오늘")
        LocalDate tradeDate,
        @Schema(description = "가장 가까운 수동 실행 창 시작(KST). 휴장이거나 세션을 읽지 못하면 null")
        @Nullable OffsetDateTime windowStart,
        @Schema(description = "가장 가까운 수동 실행 창 끝(KST, 이 시각은 포함하지 않음). 휴장이거나 세션을 읽지 못하면 null")
        @Nullable OffsetDateTime windowEnd
) {
    public static SchedulerTriggerResponse from(ManualRunCheck check) {
        Window window = check.window();
        return new SchedulerTriggerResponse(check.rejectReason() == null, check.rejectReason(), check.tradeDate(),
                window == null ? null : window.start().atZone(TimeZones.KST).toOffsetDateTime(),
                window == null ? null : window.end().atZone(TimeZones.KST).toOffsetDateTime());
    }
}
