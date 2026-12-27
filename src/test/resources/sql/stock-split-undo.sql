-- 주식분할 수동 반영 되돌리기 — 전략 하나, 분할 하나
-- <STRATEGY_ID>와 <SPLIT_ID>를 바꿔 실행한다. DO 블록 하나라 중간에 멈추면 아무것도 바뀌지 않는다
-- 반영 뒤에 체결·투자금 조정·새 사이클이 원장에 들어왔거나 새 주문이 있으면 멈춘다 — 그때는 이 절차를 쓰지 않고 새로 판단한다
DO $$
DECLARE
    v_strategy uuid := '<STRATEGY_ID>';
    v_split    uuid := '<SPLIT_ID>';
    v_cycle    uuid;                                       -- 최신 사이클
    v_app      trading.strategy_split_application%ROWTYPE; -- 반영 기록
    v_prev     trading.cycle_position%ROWTYPE;             -- 반영 직전 원장 행
    v_first    trading.cycle_position%ROWTYPE;             -- 반영 뒤 첫 행
    v_last     trading.cycle_position%ROWTYPE;             -- 반영 뒤 마지막 행
    v_rows     int;                                        -- 반영 뒤 행 수
BEGIN
    -- 앱과 같은 순서로 잠근다: 분할 → 최신 사이클 → 반영 기록
    PERFORM 1 FROM trading_ref.stock_split WHERE id = v_split FOR NO KEY UPDATE;
    SELECT id INTO v_cycle FROM trading.strategy_cycle WHERE strategy_id = v_strategy ORDER BY created_at DESC LIMIT 1;
    PERFORM 1 FROM trading.strategy_cycle WHERE id = v_cycle FOR NO KEY UPDATE;
    SELECT * INTO v_app FROM trading.strategy_split_application
     WHERE strategy_id = v_strategy AND stock_split_id = v_split AND status = 'APPLIED' FOR UPDATE;
    IF NOT FOUND THEN
        RAISE EXCEPTION '반영한 기록이 없습니다.';
    END IF;
    -- 잠금을 기다리는 동안 열린 사이클도 여기서 걸린다
    IF v_app.strategy_cycle_id IS DISTINCT FROM
       (SELECT id FROM trading.strategy_cycle WHERE strategy_id = v_strategy ORDER BY created_at DESC LIMIT 1) THEN
        RAISE EXCEPTION '반영 뒤에 새 사이클이 열려 되돌리지 않습니다.';
    END IF;
    IF EXISTS (SELECT 1 FROM trading.cycle_capital_event WHERE strategy_cycle_id = v_app.strategy_cycle_id AND occurred_at >= v_app.applied_at) THEN
        RAISE EXCEPTION '반영 뒤에 투자금 조정이 있어 되돌리지 않습니다.';
    END IF;
    -- 환산한 수량과 가격으로 만든 주문이 남았거나 증권사에 나간 적이 있으면 원장을 되돌려도 체결이 분할 뒤 기준으로 들어온다
    IF EXISTS (SELECT 1 FROM trading.orders o JOIN trading.strategy_cycle c ON c.id = o.strategy_cycle_id
                WHERE c.strategy_id = v_strategy AND o.created_at >= v_app.applied_at
                  AND (o.status IN ('PLANNED', 'SUBMITTING', 'PLACED') OR o.external_order_id IS NOT NULL)) THEN
        RAISE EXCEPTION '반영 뒤에 만든 주문이 있어 되돌리지 않습니다.';
    END IF;

    SELECT count(*) INTO v_rows FROM trading.cycle_position
     WHERE strategy_cycle_id = v_app.strategy_cycle_id AND created_at >= v_app.applied_at;
    SELECT * INTO v_prev FROM trading.cycle_position
     WHERE strategy_cycle_id = v_app.strategy_cycle_id AND created_at < v_app.applied_at ORDER BY created_at DESC, id DESC LIMIT 1;
    SELECT * INTO v_first FROM trading.cycle_position
     WHERE strategy_cycle_id = v_app.strategy_cycle_id AND created_at >= v_app.applied_at ORDER BY created_at, id LIMIT 1;
    SELECT * INTO v_last FROM trading.cycle_position
     WHERE strategy_cycle_id = v_app.strategy_cycle_id ORDER BY created_at DESC, id DESC LIMIT 1;

    -- 반영 뒤 행은 환산 행과 따로 기록한 끝수 대금 행뿐이어야 하고, 값도 기록과 같아야 한다(시드 수정처럼 행을 고치는 변경도 잡는다)
    IF NOT (v_rows = CASE WHEN v_app.cycle_position_id IS NULL THEN 0 ELSE 1 END
            OR (v_app.cash_in_lieu IS NOT NULL AND v_rows = CASE WHEN v_app.cycle_position_id IS NULL THEN 1 ELSE 2 END
                AND v_first.deposit = CASE WHEN v_app.cycle_position_id IS NULL THEN v_last.deposit ELSE v_prev.deposit END))
       OR (v_app.cycle_position_id IS NOT NULL AND v_first.id IS DISTINCT FROM v_app.cycle_position_id)
       OR (v_prev.holdings, v_prev.avg_price, v_prev.closing_price)
          IS DISTINCT FROM (v_app.before_holdings, v_app.before_avg_price, v_app.before_closing_price)
       OR (v_last.deposit, v_last.holdings, v_last.avg_price, v_last.closing_price)
          IS DISTINCT FROM (v_prev.deposit + COALESCE(v_app.cash_in_lieu, 0), v_app.applied_holdings, v_app.applied_avg_price, v_app.applied_closing_price) THEN
        RAISE EXCEPTION '반영 뒤에 다른 원장 변경이 있어 되돌리지 않습니다.';
    END IF;

    -- 기록을 먼저 고친다 — 포지션 FK가 ON DELETE CASCADE라 행부터 지우면 기록도 사라져 전략이 막히지 않는다
    UPDATE trading.strategy_split_application
       SET status = 'PENDING', cycle_position_id = NULL, cash_in_lieu = NULL,
           before_holdings = NULL, before_avg_price = NULL, before_closing_price = NULL,
           applied_holdings = NULL, applied_avg_price = NULL, applied_closing_price = NULL,
           applied_by = NULL, applied_at = NULL, updated_at = now()
     WHERE id = v_app.id;
    -- 반영하면서 닫은 거래일을 다시 연다(그 마커만 기록 시각이 반영 시각과 같다) — 남기면 분할 전 체결이 영영 원장에 들어가지 않는다
    DELETE FROM trading.trading_batch_report WHERE strategy_id = v_strategy AND created_at = v_app.applied_at;
    DELETE FROM trading.cycle_position WHERE strategy_cycle_id = v_app.strategy_cycle_id AND created_at >= v_app.applied_at;
END $$;
