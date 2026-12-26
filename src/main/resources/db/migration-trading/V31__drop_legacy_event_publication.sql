-- contract-ok: 이벤트 저장·재발행은 public.event_publication만 쓴다. 직전 운영 이미지도 이 테이블을 읽지 않는다
-- 운영 확인(2026-12-24): 0행. kista-infra 배포 전 검사(pre-apply.sh)가 이 테이블을 조회하지 않게 된 뒤에만 배포한다
-- V30이 운영에 적용된 뒤에만 배포한다(이유는 root V18과 같다)
DROP TABLE trading.event_publication;
