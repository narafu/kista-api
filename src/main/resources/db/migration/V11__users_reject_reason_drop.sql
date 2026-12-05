-- contract-ok: 코드 참조 제거(04c2cb966) 배포 완료 뒤의 contract 단계
-- 배포 전제: kista-web·kista-worker 둘 다 04c2cb966 이상이 떠 있어야 한다. 적용 뒤에는 reject_reason을 매핑하는 3a52c4ece 이하로 롤백할 수 없다(validate 기동 실패).
-- 가입 반려 사유 기능은 U7에서 폐기했다. 운영 값 있는 행 0건(2026-12-06 조회), 이 컬럼에 걸린 인덱스는 없다.
ALTER TABLE public.users DROP COLUMN IF EXISTS reject_reason;
