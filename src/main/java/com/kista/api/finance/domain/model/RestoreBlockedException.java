package com.kista.api.finance.domain.model;

// 삭제 실행 취소(restore)가 기록 바깥의 상태 때문에 막힘 — 연결된 계좌가 삭제됨, 상위 카테고리가 삭제됨·공유 상태가 바뀜,
// 입력자가 탈퇴함. 입력이 틀린 게 아니라 상태 충돌이라 409(ErrorCode.RESTORE_BLOCKED), 사유는 문구(detail)로 보인다(D4)
public class RestoreBlockedException extends RuntimeException {
    public RestoreBlockedException(String message) {
        super(message);
    }
}
