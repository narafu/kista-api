package com.kista.api.notify.adapter.out.gateway;

import com.kista.shared.kernel.AdminNotificationType;
import com.kista.shared.platform.scheduling.SchedulerLifecycleEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.Set;

// SchedulerJobRunner가 발행하는 생명주기 이벤트를 구독해 관리자 알림으로 중계한다.
// 스케쥴러는 @Transactional 밖에서 실행되므로 fallbackExecution=true로 발행 시점에 동기 실행되게 한다.
@Component
@RequiredArgsConstructor
public class SchedulerNotifier {

    // trading-core 잡 이름 — 시작·완료는 매 거래일 반복돼 알리지 않고 실패만 알린다. 배치가 통째로 실패하면
    // (대상 조회·계획 예외) SchedulerJobRunner가 예외를 삼켜 이 알림이 없으면 드러나지 않는다. 스케줄러가 먼저 알린 실패(창 경과·세션 조회 실패)는 2건이 간다
    // 캘린더 갱신이 계속 실패하면(API 키 만료 등) 임시 휴장이 예약에 반영되지 않는다
    // trading-core에 잡이 생기거나 이름이 바뀌면 SchedulerNotifierTradingJobsTest가 실패한다
    static final Set<String> TRADING_JOBS = Set.of(
            "장 개시 스케쥴러", "장 개시 스케쥴러 수동",
            "마감 매매 스케쥴러", "마감 매매 스케쥴러 수동", "마감 리포트", "마감 리포트 재개",
            "기동 시 캘린더 초기 적재", "연간 캘린더 갱신 스케쥴러", "일간 캘린더 갱신 스케쥴러",
            "매매 배치 기록 정리 스케쥴러");

    // 매시 도는 root 잡 — 완료를 알리면 하루 24건이라 실패만 알린다(SignupCleanupScheduler)
    static final Set<String> HOURLY_JOBS = Set.of("동의 전 가입 정리 스케쥴러");

    private final AdminNotifier adminNotifier; // 관리자 알림

    @TransactionalEventListener(fallbackExecution = true)
    public void onSchedulerLifecycle(SchedulerLifecycleEvent event) {
        if ((TRADING_JOBS.contains(event.jobName()) || HOURLY_JOBS.contains(event.jobName())) && event.phase() != SchedulerLifecycleEvent.Phase.FAILED) return;
        switch (event.phase()) {
            case COMPLETED -> adminNotifier.notifyInfo(AdminNotificationType.SYSTEM, event.jobName() + " 완료");
            case SKIPPED -> adminNotifier.notifyInfo(AdminNotificationType.SYSTEM, event.jobName() + " 건너뜀 — 같은 작업이 실행 중이거나 방금 성공해 락이 남아 있어요");
            // 전체 스택은 SchedulerJobRunner.log.error가 남기므로 여기선 message만 래핑 (EPR 직렬화 안전)
            case FAILED -> adminNotifier.notifyError(new RuntimeException("[" + event.jobName() + "] " + event.errorMessage()));
        }
    }
}
