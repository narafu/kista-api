-- contract-ok: V32를 실은 이미지부터 이 테이블 4개를 읽지 않고 쓰기만 한다. 이 이미지는 쓰지도 않으므로 두 role을 함께 배포한다.
-- 되돌릴 수 없다 — 앞선 이미지는 기동할 때 Entity 검증(ddl-auto validate)에서 실패한다.
-- 값의 원본은 V32가 부모(strategy_version·strategy_cycle·cycle_position)에 옮긴 컬럼이다.

-- 부모와 옛 테이블의 값이 하나라도 다르면 지우지 않고 멈춘다 — V32 배포를 되돌린 동안 옛 테이블에만 쓰인 값이 있을 수 있다
DO $$
DECLARE
    mismatched BIGINT;
BEGIN
    SELECT (SELECT count(*) FROM trading.strategy_version sv
            LEFT JOIN trading.strategy_infinite_version i ON i.strategy_version_id = sv.id
            LEFT JOIN trading.strategy_vr_version v ON v.strategy_version_id = sv.id
            WHERE (sv.division_count, sv.interval_weeks, sv.band_width, sv.recurring_amount, sv.initial_gradient, sv.g_grace_weeks, sv.g_step_weeks,
                   sv.g_max, sv.initial_pool_limit_rate, sv.p_grace_weeks, sv.p_step_weeks, sv.pool_limit_floor)
               IS DISTINCT FROM
                  (i.division_count, v.interval_weeks, v.band_width, v.recurring_amount, v.initial_gradient, v.g_grace_weeks, v.g_step_weeks,
                   v.g_max, v.initial_pool_limit_rate, v.p_grace_weeks, v.p_step_weeks, v.pool_limit_floor))
         + (SELECT count(*) FROM trading.strategy_cycle sc
            LEFT JOIN trading.strategy_cycle_vr v ON v.strategy_cycle_id = sc.id
            WHERE (sc.vr_value, sc.vr_gradient, sc.vr_pool_limit_rate, sc.vr_ramp_weeks, sc.vr_rollover_hold_reason)
               IS DISTINCT FROM (v.value, v.gradient, v.pool_limit_rate, v.ramp_weeks, v.rollover_hold_reason))
         + (SELECT count(*) FROM trading.cycle_position cp
            LEFT JOIN trading.cycle_position_infinite i ON i.cycle_position_id = cp.id
            WHERE cp.reverse_mode IS DISTINCT FROM i.is_reverse_mode)
    INTO mismatched;
    IF mismatched > 0 THEN
        RAISE EXCEPTION '부모 컬럼과 옛 상세 테이블의 값이 다른 행 %건 — 테이블을 지우지 않는다', mismatched;
    END IF;
END $$;

DROP TABLE trading.strategy_infinite_version;
DROP TABLE trading.strategy_vr_version;
DROP TABLE trading.strategy_cycle_vr;
DROP TABLE trading.cycle_position_infinite;
