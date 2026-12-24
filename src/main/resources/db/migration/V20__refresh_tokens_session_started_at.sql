-- 로그인 세션이 시작된 시각 — 토큰을 회전해도 이어받아 로그인 후 90일이 지나면 다시 로그인하게 한다(TokenConstants.SESSION_MAX).
-- 기존 행은 DEFAULT로 적용 시점부터 센다 — 배포와 함께 한꺼번에 로그아웃되지 않게 한다. 그때부터 계속 쓴 세션은 적용 시각 + 90일에 함께 끝난다.
-- expand 단계: DEFAULT가 있어 이 컬럼을 모르는 직전 이미지의 INSERT도 통과한다. 그 이미지가 회전한 세션은 그 시각부터 다시 센다.
-- 컬럼 순서 규칙 예외: ADD COLUMN은 항상 맨 뒤(created_at 뒤)다
ALTER TABLE public.refresh_tokens ADD COLUMN session_started_at TIMESTAMPTZ NOT NULL DEFAULT now();
