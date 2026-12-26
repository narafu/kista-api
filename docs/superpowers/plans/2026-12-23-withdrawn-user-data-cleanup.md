# 이미 탈퇴한 사용자의 남은 비밀값 정리 절차

탈퇴 처리에서 이메일·텔레그램 연결 정보·가계부 계좌번호를 비우는 수정이 **web·worker 모두 배포된 뒤** api-deploy 세션이 한 번 실행한다(2026-12-23 사용자 결정). 1단계 건수를 사용자에게 보이고 확인을 받은 뒤 2단계를 실행한다. 먼저 실행하면 그 사이 옛 코드로 탈퇴한 행이 남는다. 실행이 끝나면 이 파일을 지운다.

- 되돌릴 수 없다. 실행 전에 그날 백업이 성공했는지 확인한다.
- 대상은 `deleted_at`이 있는 사용자뿐이다. 활성 사용자와 활성 가계부 계좌는 건드리지 않는다.
- 지난 백업 파일에는 값이 남아 있고, 버킷 보관 기간이 지나면 사라진다.

## 1. 대상 건수 확인 (읽기 전용)

```sql
SELECT count(*) AS users_to_clear FROM public.users
 WHERE deleted_at IS NOT NULL
   AND (email IS NOT NULL OR telegram_bot_token IS NOT NULL OR telegram_chat_id IS NOT NULL OR telegram_bot_username IS NOT NULL);

SELECT count(*) FILTER (WHERE a.deleted_at IS NOT NULL) AS accounts_to_clear,
       count(*) FILTER (WHERE a.deleted_at IS NULL)     AS unexpected_active
  FROM finance.finance_accounts a JOIN public.users u ON u.id = a.user_id
 WHERE u.deleted_at IS NOT NULL AND (a.account_no IS NOT NULL OR a.account_no_hash IS NOT NULL);
```

`unexpected_active`가 0이 아니면 탈퇴 정리가 끝나지 않은 사용자가 있다는 뜻이다. 멈추고 원인을 먼저 본다.

## 2. 정리

```sql
BEGIN;

UPDATE public.users
   SET email = NULL, telegram_bot_token = NULL, telegram_chat_id = NULL, telegram_bot_username = NULL
 WHERE deleted_at IS NOT NULL
   AND (email IS NOT NULL OR telegram_bot_token IS NOT NULL OR telegram_chat_id IS NOT NULL OR telegram_bot_username IS NOT NULL);

UPDATE finance.finance_accounts a
   SET account_no = NULL, account_no_hash = NULL
  FROM public.users u
 WHERE u.id = a.user_id AND u.deleted_at IS NOT NULL AND a.deleted_at IS NOT NULL
   AND (a.account_no IS NOT NULL OR a.account_no_hash IS NOT NULL);
```

두 UPDATE의 건수가 1단계의 `users_to_clear`·`accounts_to_clear`와 같으면 `COMMIT;`, 다르면 `ROLLBACK;`.

## 3. 확인

1단계 쿼리를 다시 실행해 모두 0인지 본다.
