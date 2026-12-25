package com.kista.tradingcore.broker.adapter.out.persistence;

import com.kista.shared.platform.crypto.AesCryptoService;
import com.kista.shared.platform.crypto.AesStringConverter;
import org.jspecify.annotations.Nullable;

// 증권사 토큰 AES 암복호화 — 풀지 못하는 값은 null로 읽어 캐시 미스로 본다.
// 토큰은 다시 발급받으면 되는 캐시라, 배포 중 옛 이미지가 남긴 평문 행이나 키 교체가 주문을 막지 않게 한다
class BrokerTokenConverter extends AesStringConverter {

    BrokerTokenConverter(AesCryptoService crypto) {
        super(crypto);
    }

    @Override
    public @Nullable String convertToEntityAttribute(@Nullable String cipher) {
        try {
            return super.convertToEntityAttribute(cipher);
        } catch (IllegalStateException _) {
            return null;
        }
    }
}
