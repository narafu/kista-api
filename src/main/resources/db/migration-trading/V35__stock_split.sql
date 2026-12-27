-- 주식분할 1건(종목×분할일). 비율을 아직 모르면 from·to가 둘 다 NULL이다
CREATE TABLE trading_ref.stock_split (
    id            uuid NOT NULL,
    ticker        character varying(20) NOT NULL,
    ex_date       date NOT NULL,
    from_quantity numeric(12,4),
    to_quantity   numeric(12,4),
    source        character varying(20) NOT NULL,
    external_id   character varying(64),
    status        character varying(20) NOT NULL,
    decided_by    uuid,
    created_at    timestamp with time zone DEFAULT now() NOT NULL,
    updated_at    timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT stock_split_pkey PRIMARY KEY (id),
    CONSTRAINT uq_stock_split_ticker_ex_date UNIQUE (ticker, ex_date),
    CONSTRAINT ck_stock_split_ratio CHECK (
        (from_quantity IS NULL AND to_quantity IS NULL)
        OR (from_quantity IS NOT NULL AND to_quantity IS NOT NULL AND from_quantity > 0 AND to_quantity > 0
            AND from_quantity <> to_quantity))
);

-- 분할의 전략별 반영 기록. 투자금·시드 수정이 최신 포지션 행을 그 자리에서 고치므로 반영 전후 값을 따로 남긴다
CREATE TABLE trading.strategy_split_application (
    id                    uuid NOT NULL,
    strategy_id           uuid NOT NULL,
    stock_split_id        uuid NOT NULL,
    strategy_cycle_id     uuid,
    cycle_position_id     uuid,
    cash_in_lieu          numeric(20,2),
    status                character varying(20) NOT NULL,
    before_holdings       numeric(20,8),
    before_avg_price      numeric(20,2),
    before_closing_price  numeric(12,2),
    applied_holdings      numeric(20,8),
    applied_avg_price     numeric(20,2),
    applied_closing_price numeric(12,2),
    applied_by            uuid,
    applied_at            timestamp with time zone,
    created_at            timestamp with time zone DEFAULT now() NOT NULL,
    updated_at            timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT strategy_split_application_pkey PRIMARY KEY (id),
    CONSTRAINT strategy_split_application_strategy_id_fkey FOREIGN KEY (strategy_id)
        REFERENCES trading.strategy(id) ON DELETE CASCADE,
    CONSTRAINT strategy_split_application_stock_split_id_fkey FOREIGN KEY (stock_split_id)
        REFERENCES trading_ref.stock_split(id) ON DELETE RESTRICT,
    CONSTRAINT strategy_split_application_cycle_position_id_fkey FOREIGN KEY (cycle_position_id)
        REFERENCES trading.cycle_position(id) ON DELETE CASCADE,
    CONSTRAINT uq_strategy_split_application UNIQUE (strategy_id, stock_split_id)
);
