-- 런타임 설정을 한 행으로 합친다(expand): 가입 승인·벤치마크는 이 테이블의 'runtime' 행, 증권사 허용·전략 생성 정책은
-- 운영에서 실제로 읽히던 trading.trading_runtime_settings의 'trading-policy' 행이 기준이다. 결과 모양은 관리자 설정 응답과 같다
-- (auth·brokers·strategies{enabled, fields}·benchmarks).
-- 옛 두 행은 고치지 않는다 — 순차 교체 중이거나 되돌린 직전 이미지가 계속 읽는다. 행과 옛 테이블은 다음 배포에서 지운다(contract).
-- 다른 서비스 스키마 참조 금지의 예외(소유권 이동 시점의 일회성 이관). root가 trading보다 먼저 migrate하므로 빈 DB에는
-- 옛 테이블이 아직 없다 — 그때는 건너뛰고 앱 기본값을 쓴다. 없는 섹션도 앱이 기본값으로 보충한다.
DO $$
BEGIN
    IF to_regclass('trading.trading_runtime_settings') IS NULL THEN
        RETURN;
    END IF;
    INSERT INTO public.admin_runtime_settings (setting_key, setting_value)
    SELECT 'runtime-settings', jsonb_strip_nulls(jsonb_build_object(
            'auth', jsonb_build_object('approvalRequired', COALESCE(root.v -> 'approvalRequired', 'true'::jsonb)),
            'benchmarks', root.v -> 'benchmarks',
            'brokers', policy.v -> 'brokers',
            'strategies', (SELECT jsonb_object_agg(s.type, jsonb_build_object('enabled', s.v -> 'enabled', 'fields', s.v - 'enabled'))
                           FROM jsonb_each(policy.v -> 'strategies') AS s(type, v))))
    FROM (SELECT (SELECT setting_value FROM public.admin_runtime_settings WHERE setting_key = 'runtime') AS v) AS root
    CROSS JOIN (SELECT (SELECT setting_value FROM trading.trading_runtime_settings WHERE setting_key = 'trading-policy') AS v) AS policy
    ON CONFLICT (setting_key) DO NOTHING;
END $$;
