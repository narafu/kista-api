-- contract-ok: 05 단계 X(7a1881af3, 2026-11-29 배포)가 이 복제본의 엔티티·리스너·조인을 모두 지웠고, 현재 운영 이미지 1f00ada28도 이 테이블을 읽지 않는다
-- 2거래일 관찰(2026-12-01·12-02, 12-03 06:20 KST 정산까지) 통과 뒤 drop한다. 이후 X 이전 이미지로는 롤백할 수 없다
-- 운영 확인(2026-12-03): 2행, 이 테이블을 참조하는 FK·뷰 0개. trading-core는 TradingUserProfilePort로 root 원본을 읽는다
DROP TABLE trading.user_notify_profile;
