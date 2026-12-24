package com.kista.api.user.domain.model;

// 약관 동의 전이라 가입 신청이 끝나지 않은 회원을 승인·반려하려 할 때 발생 — 409
public class SignupIncompleteException extends IllegalStateException {
    public SignupIncompleteException() {
        super("약관 동의 전이라 가입 신청이 끝나지 않은 사용자입니다.");
    }
}
