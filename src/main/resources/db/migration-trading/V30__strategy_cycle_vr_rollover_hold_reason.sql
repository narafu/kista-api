-- VR 롤오버가 보류된 사유(VrRolloverHoldReason)를 사이클에 보관한다 — 보류가 시작되거나 사유가 바뀔 때만 알리기 위한 알림 상태이고 주문·V 계산은 읽지 않는다.
-- NULL = 보류된 적 없음. 새 사이클은 새 행이라 저절로 초기화된다. 백필하지 않는다 — 배포 때 이미 보류 중인 사이클은 한 번 더 알린다.
-- expand 단계: nullable로 추가해 직전 이미지(다른 role)와 호환된다.

-- 컬럼 순서 규칙 예외: ADD COLUMN은 항상 맨 뒤(ramp_weeks 뒤)다 — V28과 같은 수용 예외
ALTER TABLE trading.strategy_cycle_vr ADD COLUMN rollover_hold_reason VARCHAR(20);
