package com.kista.api.notify.adapter.out.gateway;

import com.kista.shared.kernel.AdminNotificationType;
import com.kista.shared.platform.scheduling.SchedulerLifecycleEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class SchedulerNotifierTest {

    @Mock AdminNotifier adminNotifier;

    @Test
    void SKIPPED는_건너뜀_정보_알림() {
        new SchedulerNotifier(adminNotifier).onSchedulerLifecycle(SchedulerLifecycleEvent.skipped("KB Land 주택 벤치마크 수집 스케쥴러 수동"));
        verify(adminNotifier).notifyInfo(org.mockito.ArgumentMatchers.eq(AdminNotificationType.SYSTEM), org.mockito.ArgumentMatchers.startsWith("KB Land 주택 벤치마크 수집 스케쥴러 수동 건너뜀"));
    }

    @Test
    void COMPLETED는_완료_정보_알림() {
        new SchedulerNotifier(adminNotifier).onSchedulerLifecycle(SchedulerLifecycleEvent.completed("공포탐욕지수 수집 스케쥴러"));
        verify(adminNotifier).notifyInfo(AdminNotificationType.SYSTEM, "공포탐욕지수 수집 스케쥴러 완료");
    }

    @Test
    void FAILED는_jobName_prefix를_붙여_오류_알림() {
        new SchedulerNotifier(adminNotifier).onSchedulerLifecycle(
                SchedulerLifecycleEvent.failed("공포탐욕지수 수집 스케쥴러", new IllegalStateException("boom")));
        ArgumentCaptor<Exception> captor = ArgumentCaptor.forClass(Exception.class);
        verify(adminNotifier).notifyError(captor.capture());
        assertThat(captor.getValue().getMessage()).isEqualTo("[공포탐욕지수 수집 스케쥴러] boom");
    }

    @Test
    void 매매_잡은_시작_완료를_알리지_않는다() {
        SchedulerNotifier notifier = new SchedulerNotifier(adminNotifier);

        for (String job : SchedulerNotifier.TRADING_JOBS) {
            notifier.onSchedulerLifecycle(SchedulerLifecycleEvent.skipped(job));
            notifier.onSchedulerLifecycle(SchedulerLifecycleEvent.completed(job));
        }

        verifyNoInteractions(adminNotifier);
    }

    // 캘린더 갱신 잡은 STARTED·COMPLETED를 따로 거르지 않아도 TRADING_JOBS 규칙이 같이 거른다
    @Test
    void 캘린더_잡도_실패만_알린다() {
        SchedulerNotifier notifier = new SchedulerNotifier(adminNotifier);

        notifier.onSchedulerLifecycle(SchedulerLifecycleEvent.skipped("일간 캘린더 갱신 스케쥴러"));
        notifier.onSchedulerLifecycle(SchedulerLifecycleEvent.completed("일간 캘린더 갱신 스케쥴러"));
        verifyNoInteractions(adminNotifier);

        notifier.onSchedulerLifecycle(SchedulerLifecycleEvent.failed("일간 캘린더 갱신 스케쥴러", new IllegalStateException("boom")));
        ArgumentCaptor<Exception> captor = ArgumentCaptor.forClass(Exception.class);
        verify(adminNotifier).notifyError(captor.capture());
        assertThat(captor.getValue().getMessage()).isEqualTo("[일간 캘린더 갱신 스케쥴러] boom");
    }

    // 배치 전체 실패는 SchedulerJobRunner가 삼키므로 이 알림이 없으면 드러나지 않는다
    @Test
    void 매매_잡도_실패는_알린다() {
        new SchedulerNotifier(adminNotifier).onSchedulerLifecycle(
                SchedulerLifecycleEvent.failed("장 개시 스케쥴러", new IllegalStateException("boom")));

        ArgumentCaptor<Exception> captor = ArgumentCaptor.forClass(Exception.class);
        verify(adminNotifier).notifyError(captor.capture());
        assertThat(captor.getValue().getMessage()).isEqualTo("[장 개시 스케쥴러] boom");
    }
}
