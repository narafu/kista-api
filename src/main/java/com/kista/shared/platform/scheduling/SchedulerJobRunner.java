package com.kista.shared.platform.scheduling;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.function.Supplier;

// 스케쥴러 공통 실행 골격 — "try(contexts 빌드 → 실행) → 인터럽트/예외 처리 → COMPLETED/FAILED 이벤트"
// notify 직접 호출 대신 SchedulerLifecycleEvent를 발행하고 notify가 SchedulerNotifier로 구독한다
// (모듈 순환 제거 — shared.platform은 notify를 부를 수 없다).
@Slf4j
@Component
@RequiredArgsConstructor
public class SchedulerJobRunner {

    private final ApplicationEventPublisher events;

    // BatchContext 없이 단순 Runnable 작업 실행 — KB Land·공포탐욕·ETF 시세·토큰 정리 스케쥴러용
    // 반환: 정상 완료 여부 — 예외를 FAILED로 알리고 삼키므로, 락을 쥔 호출자는 false면 락을 풀어야 바로 재시도할 수 있다
    // (SchedulerLockService.tryRunJob이 이 반환값으로 해제를 정한다)
    public boolean run(String name, Runnable job) {
        log.info("{} 시작", name);
        try {
            job.run();
            log.info("{} 완료", name);
            events.publishEvent(SchedulerLifecycleEvent.completed(name));
            return true;
        } catch (Exception e) {
            log.error("{} 오류: {}", name, e.getMessage(), e);
            events.publishEvent(SchedulerLifecycleEvent.failed(name, e));
            return false;
        }
    }

    // 수동 실행이 락에 막혀 건너뛰었음을 관리자에게 알린다 — 202만 받고 아무 일도 없던 경로를 드러낸다
    public void skipped(String name) {
        log.info("{} 건너뜀 — 락 획득 실패", name);
        events.publishEvent(SchedulerLifecycleEvent.skipped(name));
    }

    // name: 스케쥴러 표시명 (e.g., "장 개시 스케쥴러", "마감 매매 스케쥴러 수동")
    // contexts 타입은 호출 모듈 소유 — 골격은 size()만 로그에 쓰고 그대로 Action에 넘긴다 (모듈 경계상 제네릭)
    // 반환: 정상 완료 여부 — 예외로 FAILED 처리됐으면 false (heartbeat 등 완료 신호를 성공 시에만 보내기 위함)
    public <T> boolean run(String name, Supplier<List<T>> contextSupplier, Action<T> action) throws InterruptedException {
        try {
            List<T> contexts = contextSupplier.get(); // try 안 — 조회 실패도 FAILED로 잡히도록
            log.info("{} 시작 — 대상 {}개", name, contexts.size());
            action.accept(contexts);
            log.info("{} 완료", name);
            events.publishEvent(SchedulerLifecycleEvent.completed(name));
            return true;
        } catch (InterruptedException e) {
            // 배포·재기동 강제 종료 — 이벤트 발행(동기) 후 rethrow해 SchedulerLockService가 락을 즉시 해제하도록 함
            log.warn("{} 인터럽트: {}", name, e.getMessage());
            events.publishEvent(SchedulerLifecycleEvent.failed(name, e));
            throw e;
        } catch (Exception e) {
            log.error("{} 오류: {}", name, e.getMessage(), e);
            events.publishEvent(SchedulerLifecycleEvent.failed(name, e));
            return false;
        }
    }

    @FunctionalInterface
    public interface Action<T> {
        void accept(List<T> contexts) throws Exception;
    }
}
