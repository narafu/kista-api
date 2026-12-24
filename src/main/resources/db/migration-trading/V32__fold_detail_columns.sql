-- 1:1 상세 테이블 4개(strategy_infinite_version·strategy_vr_version·strategy_cycle_vr·cycle_position_infinite)를 부모 컬럼으로 옮긴다.
-- expand 단계: 부모에 nullable 컬럼을 추가하고 기존 값을 복사한다. 코드는 부모를 읽고 두 곳에 함께 쓴다 — 직전 이미지로 되돌려도 옛 테이블에 값이 있다.
-- 해당 종류가 아닌 행은 NULL이다. 옛 테이블은 두 곳의 값이 같은지 확인한 뒤 다음 배포의 contract 마이그레이션이 지운다.
-- 컬럼 순서 규칙 예외: ADD COLUMN은 항상 맨 뒤다 — V28·V30과 같은 수용 예외

ALTER TABLE trading.strategy_version
    ADD COLUMN division_count          INTEGER,
    ADD COLUMN interval_weeks          INTEGER,
    ADD COLUMN band_width              NUMERIC(20, 2),
    ADD COLUMN recurring_amount        INTEGER,
    ADD COLUMN initial_gradient        INTEGER,
    ADD COLUMN g_grace_weeks           INTEGER,
    ADD COLUMN g_step_weeks            INTEGER,
    ADD COLUMN g_max                   INTEGER,
    ADD COLUMN initial_pool_limit_rate NUMERIC(6, 2),
    ADD COLUMN p_grace_weeks           INTEGER,
    ADD COLUMN p_step_weeks            INTEGER,
    ADD COLUMN pool_limit_floor        NUMERIC(6, 2);

ALTER TABLE trading.strategy_cycle
    ADD COLUMN vr_value                NUMERIC(20, 2),
    ADD COLUMN vr_gradient             INTEGER,
    ADD COLUMN vr_pool_limit_rate      NUMERIC(6, 2),
    ADD COLUMN vr_ramp_weeks           INTEGER,
    ADD COLUMN vr_rollover_hold_reason VARCHAR(20);

ALTER TABLE trading.cycle_position
    ADD COLUMN reverse_mode BOOLEAN;

-- 옛 상세 테이블의 값 범위 제약을 그대로 옮긴다 (NULL은 통과)
ALTER TABLE trading.strategy_version
    ADD CONSTRAINT strategy_version_interval_weeks_check CHECK (interval_weeks > 0),
    ADD CONSTRAINT strategy_version_initial_gradient_check CHECK (initial_gradient > 0),
    ADD CONSTRAINT strategy_version_g_step_weeks_check CHECK (g_step_weeks >= 0),
    ADD CONSTRAINT strategy_version_g_max_check CHECK (g_step_weeks = 0 OR g_max >= initial_gradient),
    ADD CONSTRAINT strategy_version_initial_pool_limit_rate_check CHECK (initial_pool_limit_rate <= 1),
    ADD CONSTRAINT strategy_version_p_step_weeks_check CHECK (p_step_weeks >= 0),
    ADD CONSTRAINT strategy_version_pool_limit_floor_check CHECK (pool_limit_floor >= 0 AND pool_limit_floor <= initial_pool_limit_rate);

ALTER TABLE trading.strategy_cycle
    ADD CONSTRAINT strategy_cycle_vr_gradient_check CHECK (vr_gradient > 0),
    ADD CONSTRAINT strategy_cycle_vr_pool_limit_rate_check CHECK (vr_pool_limit_rate > 0 AND vr_pool_limit_rate <= 1),
    ADD CONSTRAINT strategy_cycle_vr_ramp_weeks_check CHECK (vr_ramp_weeks >= 0);

-- 백필
UPDATE trading.strategy_version sv
SET division_count = d.division_count
FROM trading.strategy_infinite_version d
WHERE d.strategy_version_id = sv.id;

UPDATE trading.strategy_version sv
SET interval_weeks          = d.interval_weeks,
    band_width              = d.band_width,
    recurring_amount        = d.recurring_amount,
    initial_gradient        = d.initial_gradient,
    g_grace_weeks           = d.g_grace_weeks,
    g_step_weeks            = d.g_step_weeks,
    g_max                   = d.g_max,
    initial_pool_limit_rate = d.initial_pool_limit_rate,
    p_grace_weeks           = d.p_grace_weeks,
    p_step_weeks            = d.p_step_weeks,
    pool_limit_floor        = d.pool_limit_floor
FROM trading.strategy_vr_version d
WHERE d.strategy_version_id = sv.id;

UPDATE trading.strategy_cycle sc
SET vr_value                = d.value,
    vr_gradient             = d.gradient,
    vr_pool_limit_rate      = d.pool_limit_rate,
    vr_ramp_weeks           = d.ramp_weeks,
    vr_rollover_hold_reason = d.rollover_hold_reason
FROM trading.strategy_cycle_vr d
WHERE d.strategy_cycle_id = sc.id;

UPDATE trading.cycle_position cp
SET reverse_mode = d.is_reverse_mode
FROM trading.cycle_position_infinite d
WHERE d.cycle_position_id = cp.id;
