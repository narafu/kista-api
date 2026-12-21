-- 가계부 금액 업무 상한(1조 원 미만, FinanceAmount.MAX = 999999999999) — 요청 검증(@Max)과 같은 값의 DB 제약.
-- 2026-12-21 운영 조회에서 상한을 넘는 행은 0건이고 테이블이 최대 1천 행 정도라 기존 행 검사까지 한 번에 건다.
-- 제약 추가만이라 스키마 형태는 직전 이미지와 호환된다(직전 이미지가 배포 사이에 상한 밖 금액을 쓰면 그 요청만 DB 오류로 실패한다).
ALTER TABLE finance.finance_transactions
    ADD CONSTRAINT finance_transactions_amount_max_check CHECK (amount <= 999999999999);
ALTER TABLE finance.finance_asset_snapshots
    ADD CONSTRAINT finance_asset_snapshots_amount_max_check CHECK (amount <= 999999999999);
ALTER TABLE finance.finance_budgets
    ADD CONSTRAINT finance_budgets_amount_max_check CHECK (amount <= 999999999999);
