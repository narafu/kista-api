-- 사이클 종료 후 재시작 정책을 cycle_seed_type(NONE·MAINTAIN·MAX)에서 자동 시작 여부 + 재투자 비율(0~100%)로 바꾼다.
-- 이관: NONE → 자동 시작 false·비율 100, MAINTAIN → true·0, MAX → true·100.
-- contract-ok: cycle_seed_type을 한 번에 DROP한다(사용자 결정 2026-12-17). 직전 이미지는 이 컬럼을 읽으므로 kista-web·kista-worker를 같은 커밋에서 함께 배포한다. 되돌리려면 새 마이그레이션으로 컬럼을 다시 만들어야 한다.

-- 컬럼 순서 규칙 예외: ADD COLUMN은 항상 맨 뒤(deleted_at 뒤)다 — V10·V12·V28과 같은 수용 예외
ALTER TABLE trading.strategy ADD COLUMN cycle_auto_start BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE trading.strategy ADD COLUMN cycle_reinvest_percent INTEGER NOT NULL DEFAULT 100;
ALTER TABLE trading.strategy ADD CONSTRAINT strategy_cycle_reinvest_percent_check CHECK (cycle_reinvest_percent BETWEEN 0 AND 100);

UPDATE trading.strategy
SET cycle_auto_start       = (cycle_seed_type <> 'NONE'),
    cycle_reinvest_percent = CASE WHEN cycle_seed_type = 'MAINTAIN' THEN 0 ELSE 100 END;

ALTER TABLE trading.strategy DROP COLUMN cycle_seed_type;
