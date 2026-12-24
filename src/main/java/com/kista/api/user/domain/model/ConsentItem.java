package com.kista.api.user.domain.model;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.modulith.NamedInterface;

// 동의 항목 — DB(user_consents.item)와 kista-ui가 쓰는 이름이라 바꾸지 않는다
@Getter
@NamedInterface("api") // 앱셸 메타 번들이 싣는다
@RequiredArgsConstructor
public enum ConsentItem {
    AGE_OVER_14("만 14세 이상 확인"), // 한 번 확인하면 다시 묻지 않는다
    TERMS("이용약관 동의"),
    PRIVACY("개인정보 수집·이용 동의");

    private final String label; // 화면 표시 이름
}
