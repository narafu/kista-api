-- 11 T4 contract — 자식 5개 테이블의 deleted_at 컬럼을 제거한다(삭제는 루트 strategy·accounts만 표시, T3 fcfff5c95에서 매핑 제거)
-- contract-ok: T3(fcfff5c95) 배포 1거래일 뒤 적용, 코드가 이 컬럼을 더는 참조하지 않아 두 role 동시 배포에도 안전하다
-- 운영 확인: 삭제 행까지 포함해 열린 사이클이 둘 이상인 전략은 없다(2026-12-06) — 새 유일 인덱스 생성이 성공한다

-- 부분 인덱스가 deleted_at을 참조하므로 컬럼을 지우기 전에 조건에서 빼 다시 만든다(안 그러면 컬럼 DROP 때 인덱스가 조용히 사라진다)
DROP INDEX trading.uq_strategy_cycle_open;
CREATE UNIQUE INDEX uq_strategy_cycle_open
    ON trading.strategy_cycle (strategy_id)
    WHERE end_date IS NULL;

ALTER TABLE trading.strategy_version DROP COLUMN deleted_at;
ALTER TABLE trading.strategy_infinite_version DROP COLUMN deleted_at;
ALTER TABLE trading.strategy_cycle DROP COLUMN deleted_at;
ALTER TABLE trading.cycle_position DROP COLUMN deleted_at;
ALTER TABLE trading.cycle_position_infinite DROP COLUMN deleted_at;
