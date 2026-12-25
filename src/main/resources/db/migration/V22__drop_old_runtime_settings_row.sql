-- 런타임 설정 합치기(V17)의 뒷정리(contract): 직전 이미지용으로 남겨 둔 옛 'runtime' 행을 지운다.
-- V17을 실은 이미지부터는 'runtime-settings' 행만 읽고 쓴다.
DELETE FROM public.admin_runtime_settings WHERE setting_key = 'runtime';
