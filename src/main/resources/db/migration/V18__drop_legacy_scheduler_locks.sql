-- contract-ok: 락 SQL은 trading.scheduler_locks만 쓴다(SchedulerLockService). 직전 운영 이미지도 이 테이블을 읽지 않는다
-- 운영 확인(2026-12-24): 옛 락 8행. 옮길 데이터가 없다
-- V16·V17이 운영에 적용된 뒤에만 배포한다. 먼저 나가면 그 둘을 실은 이미지가 Flyway 검증에 실패해 기동하지 못한다
DROP TABLE public.scheduler_locks;
