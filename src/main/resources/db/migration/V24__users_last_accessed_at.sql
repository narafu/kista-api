-- 사용자별 마지막 접속 시각(로그인·토큰 갱신 성공 시점). 과거 값은 채우지 않으며 기록이 없으면 NULL이다
ALTER TABLE public.users ADD COLUMN last_accessed_at TIMESTAMPTZ;
