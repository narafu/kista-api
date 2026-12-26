package com.kista.shared.platform.crypto;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;

@Component
public class AesCryptoService {

    private static final int IV_LENGTH = 12;      // GCM 표준 IV 길이
    private static final int TAG_LENGTH = 128;    // GCM 인증 태그 비트 수
    private static final int KEY_LENGTH = 32;     // AES-256 키 바이트 수

    private final SecretKeySpec secretKey;

    public AesCryptoService(@Value("${crypto.aes-key}") String base64Key) {
        byte[] keyBytes = Base64.getDecoder().decode(base64Key);
        // 16·24바이트는 AES-128·192로 조용히 동작하고, 그 밖의 길이는 첫 암호화에서야 실패한다 — 기동에서 막는다
        if (keyBytes.length != KEY_LENGTH) {
            throw new IllegalArgumentException("AES_ENCRYPTION_KEY는 Base64로 인코딩한 32바이트여야 합니다.");
        }
        this.secretKey = new SecretKeySpec(keyBytes, "AES");
    }

    // AES-256-GCM 암호화 — IV 랜덤 생성으로 같은 평문도 매번 다른 암호문 생성
    public String encrypt(String plainText) {
        try {
            byte[] iv = new byte[IV_LENGTH];
            new SecureRandom().nextBytes(iv);

            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, secretKey, new GCMParameterSpec(TAG_LENGTH, iv));
            byte[] encrypted = cipher.doFinal(plainText.getBytes());

            // IV(12바이트) + 암호문을 합쳐 Base64 인코딩
            byte[] combined = new byte[iv.length + encrypted.length];
            System.arraycopy(iv, 0, combined, 0, iv.length);
            System.arraycopy(encrypted, 0, combined, iv.length, encrypted.length);
            return Base64.getEncoder().encodeToString(combined);
        } catch (Exception e) {
            throw new IllegalStateException("AES-256-GCM 암호화 실패", e);
        }
    }

    public String decrypt(String encryptedText) {
        try {
            byte[] combined = Base64.getDecoder().decode(encryptedText);

            // 앞 12바이트 = IV, 나머지 = 암호문+태그
            byte[] iv = Arrays.copyOfRange(combined, 0, IV_LENGTH);
            byte[] encrypted = Arrays.copyOfRange(combined, IV_LENGTH, combined.length);

            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, secretKey, new GCMParameterSpec(TAG_LENGTH, iv));
            return new String(cipher.doFinal(encrypted));
        } catch (Exception e) {
            throw new IllegalStateException("AES-256-GCM 복호화 실패", e);
        }
    }
}
