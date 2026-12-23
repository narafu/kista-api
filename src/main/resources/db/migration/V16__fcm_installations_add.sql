-- 푸시 발송 대상을 FCM 토큰에서 FID(Firebase 설치 ID)로 옮긴다. 토큰은 전환이 끝날 때까지 fcm_device_tokens에 그대로 둔다
CREATE TABLE public.fcm_installations (
    id uuid NOT NULL,
    user_id uuid NOT NULL,
    fid character varying(64) NOT NULL,
    platform character varying(10) NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT fcm_installations_pkey PRIMARY KEY (id),
    CONSTRAINT fcm_installations_fid_key UNIQUE (fid),
    CONSTRAINT fcm_installations_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE CASCADE
);

CREATE INDEX idx_fcm_installations_user_id ON public.fcm_installations (user_id);
