package com.kista.api.user.domain.model;

// 가입 신청을 마친 회원이거나 남겨야 할 데이터가 있어 가입 취소로 지울 수 없을 때 발생 — 409
public class SignupNotCancellableException extends IllegalStateException {
    public SignupNotCancellableException() {
        super("가입을 취소할 수 없는 계정입니다.");
    }
}
