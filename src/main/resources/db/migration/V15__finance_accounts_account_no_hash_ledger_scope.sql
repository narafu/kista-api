-- 계좌번호 중복 범위를 전역에서 장부로 좁힌다(L14) — 전역 유니크는 아무 사용자나 계좌번호를 넣어 보면 그 번호가 시스템 어딘가에
-- 있는지 409로 알 수 있었고, 배우자가 같은 공동 계좌를 각자 개인 장부에 등록할 수도 없었다.
-- 개인 장부: (user_id, account_no_hash) WHERE group_id IS NULL / 그룹 장부: (group_id, account_no_hash) WHERE group_id IS NOT NULL.
-- 두 인덱스 모두 기존 조건(deleted_at IS NULL AND account_no_hash IS NOT NULL)을 그대로 둔다.
-- 새 인덱스는 기존 전역 유니크보다 좁은 범위라 기존 행은 위반할 수 없다(전역 유니크가 살아 있는 동안 만든다) — 운영에서 실패하지 않는다.
-- 직전 이미지는 서비스에서 전역 중복을 검사하므로 더 엄격할 뿐 호환된다.
CREATE UNIQUE INDEX uq_finance_accounts_personal_account_no_hash ON finance.finance_accounts USING btree (user_id, account_no_hash)
    WHERE ((group_id IS NULL) AND (deleted_at IS NULL) AND (account_no_hash IS NOT NULL));
CREATE UNIQUE INDEX uq_finance_accounts_group_account_no_hash ON finance.finance_accounts USING btree (group_id, account_no_hash)
    WHERE ((group_id IS NOT NULL) AND (deleted_at IS NULL) AND (account_no_hash IS NOT NULL));
DROP INDEX finance.uq_finance_accounts_account_no_hash;
