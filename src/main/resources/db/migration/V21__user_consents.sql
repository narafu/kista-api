-- 약관 동의 기록 — 기능은 application.yml terms.versions에 버전이 들어가기 전까지 꺼져 있다
-- 동의 전 신규 가입 시각. null이면 가입 신청을 마쳤거나 이 기능 전에 가입한 회원
ALTER TABLE public.users ADD COLUMN signup_pending_at TIMESTAMPTZ;

-- 동의 전 가입 정리 스케쥴러 조회용 — 대부분 null이라 부분 인덱스
CREATE INDEX idx_users_signup_pending_at ON public.users (signup_pending_at) WHERE signup_pending_at IS NOT NULL;

-- 버전·항목·시각만 남긴다(IP·User-Agent 없음). 동의한 회원 행의 하드 삭제는 FK가 막는다
CREATE TABLE public.user_consents (
    id            UUID        NOT NULL,
    user_id       UUID        NOT NULL,
    terms_version VARCHAR(20) NOT NULL,
    item          VARCHAR(20) NOT NULL,
    agreed_at     TIMESTAMPTZ NOT NULL,
    CONSTRAINT user_consents_pkey PRIMARY KEY (id),
    CONSTRAINT uq_user_consents_user_version_item UNIQUE (user_id, terms_version, item),
    CONSTRAINT user_consents_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users (id) ON DELETE RESTRICT
);
