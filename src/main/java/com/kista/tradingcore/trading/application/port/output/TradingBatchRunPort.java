package com.kista.tradingcore.trading.application.port.output;

import com.kista.tradingcore.trading.domain.model.TradingBatchJob;
import com.kista.tradingcore.trading.domain.model.TradingBatchPhase;
import com.kista.tradingcore.trading.domain.model.UnreportedDay;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

// 매매 배치 재개 체크포인트 저장소 — 단계 기록 + 전략별 리포트 완료 마커
public interface TradingBatchRunPort {
    // (job, 거래일) 마지막 기록 단계 — 실행 이력 없으면 empty
    Optional<TradingBatchPhase> findPhase(TradingBatchJob job, LocalDate tradeDate);

    // 단계 upsert
    void recordPhase(TradingBatchJob job, LocalDate tradeDate, TradingBatchPhase phase);

    // 전략의 당일 리포트(cycle_position 저장) 완료 여부
    boolean isReported(LocalDate tradeDate, UUID strategyId);

    // 리포트 완료 마커 기록 — 중복 호출 무해
    void markReported(LocalDate tradeDate, UUID strategyId);

    // tradeDate보다 앞선 미리포트 거래일(오래된 순) — "지난 거래일 체결이 원장에 있는가" 판정의 단일 출처.
    // 진행 중 사이클의 증권사 접수 주문(마커 없음)과 결과 불명(SUBMITTING) 주문(마커·사이클 종료와 무관)을 보고, 배치 단계(CLOSE DONE)는 보지 않는다
    List<UnreportedDay> findUnreportedBefore(LocalDate tradeDate);

    // 그 전략에 tradeDate보다 앞선 미리포트 거래일이 있는지
    boolean hasUnreportedBefore(LocalDate tradeDate, UUID strategyId);

    // before보다 앞선 거래일의 단계 기록과 리포트 마커를 지운다 — 반환: 지운 행 수.
    // 오늘보다 앞선 미리포트 거래일이 남아 있으면 마커는 지우지 않는다(지우면 findUnreportedBefore가 그날을 놓친다)
    int deleteBefore(LocalDate before);
}
