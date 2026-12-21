-- 가계부 금액 업무 상한(1조 원 미만, FinanceAmount.MAX = 999999999999) — 요청 검증(@Max)과 같은 값의 DB 제약(L13).
-- 운영에 이미 상한을 넘는 행이 있어도 배포가 실패하지 않도록 NOT VALID로 추가한다: 새로 쓰는 행(INSERT·UPDATE)부터 검사하고,
-- 기존 행은 위반이 없을 때만 같은 마이그레이션에서 VALIDATE한다. 위반이 있으면 제약은 NOT VALID로 남는다 —
-- prod-check 쿼리로 행을 확인·정정한 뒤 ALTER TABLE ... VALIDATE CONSTRAINT를 별도 마이그레이션으로 건다.
-- 제약 추가만이라 스키마 형태는 직전 이미지와 호환된다(직전 이미지가 배포 사이에 상한 밖 금액을 쓰면 그 요청만 DB 오류로 실패한다).
ALTER TABLE finance.finance_transactions
    ADD CONSTRAINT finance_transactions_amount_max_check CHECK (amount <= 999999999999) NOT VALID;
ALTER TABLE finance.finance_asset_snapshots
    ADD CONSTRAINT finance_asset_snapshots_amount_max_check CHECK (amount <= 999999999999) NOT VALID;
ALTER TABLE finance.finance_budgets
    ADD CONSTRAINT finance_budgets_amount_max_check CHECK (amount <= 999999999999) NOT VALID;

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM finance.finance_transactions WHERE amount > 999999999999) THEN
        ALTER TABLE finance.finance_transactions VALIDATE CONSTRAINT finance_transactions_amount_max_check;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM finance.finance_asset_snapshots WHERE amount > 999999999999) THEN
        ALTER TABLE finance.finance_asset_snapshots VALIDATE CONSTRAINT finance_asset_snapshots_amount_max_check;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM finance.finance_budgets WHERE amount > 999999999999) THEN
        ALTER TABLE finance.finance_budgets VALIDATE CONSTRAINT finance_budgets_amount_max_check;
    END IF;
END $$;
