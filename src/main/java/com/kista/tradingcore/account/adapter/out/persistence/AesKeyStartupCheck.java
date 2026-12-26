package com.kista.tradingcore.account.adapter.out.persistence;

import com.kista.shared.platform.crypto.AesCryptoService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;

// 기동 점검 — 저장된 앱키 암호문을 하나도 풀지 못하면 AES 키가 바뀐 것이라 기동을 막는다.
// 그대로 뜨면 매매 배치가 전부 실패하고, 새 행이 다른 키로 저장돼 두 키가 섞인다.
// 웹 서버·스케줄러가 시작되기 전에 돌도록 SmartInitializingSingleton을 쓴다
@Component
@RequiredArgsConstructor
class AesKeyStartupCheck implements SmartInitializingSingleton {

    private static final int SAMPLE_SIZE = 20; // 손상된 행 몇 개 때문에 기동이 막히지 않게 여러 행을 본다

    private final JdbcTemplate jdbc; // 엔티티로 읽으면 한 행만 손상돼도 조회 전체가 실패해 암호문을 직접 읽는다
    private final AesCryptoService crypto;

    @Override
    public void afterSingletonsInstantiated() {
        List<String> samples = jdbc.queryForList(
                "SELECT app_key FROM trading.accounts WHERE deleted_at IS NULL AND app_key IS NOT NULL ORDER BY id LIMIT " + SAMPLE_SIZE,
                String.class);
        if (!samples.isEmpty() && samples.stream().noneMatch(this::decryptable)) {
            throw new IllegalStateException("AES_ENCRYPTION_KEY로 저장된 계좌 자격증명을 복호화할 수 없습니다.");
        }
    }

    private boolean decryptable(String cipher) {
        try {
            crypto.decrypt(cipher);
            return true;
        } catch (IllegalStateException _) {
            return false;
        }
    }
}
