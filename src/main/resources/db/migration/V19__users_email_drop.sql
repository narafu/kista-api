-- 회원 이메일 삭제 — 수집을 멈췄고 쓰는 기능이 없다. 탈퇴 회원 행도 포함한다
-- contract-ok: 앞 배포(이메일 수집 중단 커밋)부터 web·worker 모두 email 열을 읽거나 쓰지 않는다. 그 이미지가 두 role에 떠 있을 때만 낸다
-- 이 마이그레이션 뒤에는 수집 중단 커밋보다 앞선 이미지로 되돌릴 수 없다(email 매핑 때문에 기동 검증 실패)
-- DROP COLUMN은 저장된 값을 남긴 채 열만 숨기므로 먼저 비운다
UPDATE public.users SET email = NULL WHERE email IS NOT NULL;
ALTER TABLE public.users DROP COLUMN email;
