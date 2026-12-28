-- contract-ok: 메리츠 토큰을 메모리(MeritzTokenCache)에 두는 이미지부터 web·worker 모두 이 테이블을 읽지도 쓰지도 않는다. 그 이미지가 두 role에 뜬 뒤에만 배포한다.
-- 되돌릴 수 없다 — 그보다 앞선 이미지는 기동할 때 Entity 검증(ddl-auto validate)에서 실패한다. 남은 행은 만료됐거나 다시 발급하면 되는 토큰이라 옮기지 않는다.
DROP TABLE trading.broker_tokens;
