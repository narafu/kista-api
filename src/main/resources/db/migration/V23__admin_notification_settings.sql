-- 관리자별 관리자 알림 설정 — 행이 없으면 앱이 기본값(푸시, 모든 종류 켜짐)으로 본다
CREATE TABLE public.admin_notification_settings (
    user_id               UUID         NOT NULL,
    notification_channel  VARCHAR(20)  NOT NULL,
    telegram_bot_token    VARCHAR(512), -- AES-256 암호문
    telegram_chat_id      VARCHAR(50),
    telegram_bot_username VARCHAR(64),
    error_enabled         BOOLEAN      NOT NULL DEFAULT TRUE,
    signup_enabled        BOOLEAN      NOT NULL DEFAULT TRUE,
    system_enabled        BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at            TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at            TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT admin_notification_settings_pkey PRIMARY KEY (user_id),
    -- 탈퇴는 소프트 삭제라 앱이 직접 지운다. CASCADE는 동의 전 가입의 하드 삭제용
    CONSTRAINT admin_notification_settings_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users (id) ON DELETE CASCADE
);
