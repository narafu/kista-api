-- 알림 채널 기본값을 NONE에서 FCM으로 바꾼다(User.DEFAULT_CHANNEL) — 로그인 시 UI가 푸시 등록을 안내해 기본으로 앱 푸시를 받게 한다
-- 기존 사용자 중 NONE은 FCM으로 보정(2026-12-15 운영 ACTIVE 2명). 직접 끈 것인지 기본값인지 구분할 수 없어 사용자 결정으로 일괄 보정한다.
-- PENDING도 승인 뒤 NONE으로 남지 않게 상태 조건 없이 보정한다. 컬럼 DEFAULT는 앱이 INSERT에서 값을 직접 넣어 쓰이지 않지만 V1의 'TELEGRAM'을 코드 기본값과 맞춘다
-- 데이터 보정·DEFAULT 변경만(스키마 형태 불변)이라 구 이미지와 호환
UPDATE public.users
SET notification_channel = 'FCM'
WHERE notification_channel = 'NONE'
  AND deleted_at IS NULL;

ALTER TABLE public.users ALTER COLUMN notification_channel SET DEFAULT 'FCM';
