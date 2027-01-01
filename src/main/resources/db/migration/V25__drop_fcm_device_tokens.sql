-- contract-ok: 옛 FCM 토큰 경로를 걷은 이미지부터 web·worker 모두 이 테이블을 읽지도 쓰지도 않는다. 그 이미지가 두 role에 뜬 뒤에만 배포한다.
-- 되돌릴 수 없다 — 그보다 앞선 이미지는 기동할 때 Entity 검증(ddl-auto validate)에서 실패한다. 푸시는 fcm_installations의 FID로만 보내므로 옮길 행이 없다.
-- V16~V24가 운영에 적용된 뒤에만 배포한다. 먼저 나가면 그 번호를 실은 이미지가 Flyway 검증에 실패해 기동하지 못한다.
DROP TABLE public.fcm_device_tokens;
