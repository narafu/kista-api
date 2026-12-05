-- 11 T6(D3): 계좌를 삭제하면 앱키·시크릿을 NULL로 비운다. 활성 계좌는 계속 앱이 값을 채운다.
-- NOT NULL 해제는 expand라 직전 이미지(항상 값을 쓰는 코드)와 호환된다. account_no는 V10에서 이미 NULL 허용
ALTER TABLE trading.accounts
    ALTER COLUMN app_key DROP NOT NULL,
    ALTER COLUMN secret_key DROP NOT NULL;
