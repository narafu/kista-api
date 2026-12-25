-- contract-ok: root V17을 실은 이미지부터 이 테이블을 읽지도 쓰지도 않는다. 그 이미지가 두 role에 뜬 뒤에만 배포한다.
-- 값은 root V17이 public.admin_runtime_settings의 'runtime-settings' 행으로 옮겼다.
DROP TABLE trading.trading_runtime_settings;
