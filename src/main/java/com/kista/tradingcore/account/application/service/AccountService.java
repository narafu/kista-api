package com.kista.tradingcore.account.application.service;

import com.kista.tradingcore.broker.application.port.output.BrokerConnectionTestPort;
import com.kista.tradingcore.broker.application.port.output.AccountTokenEvictionPort;
import com.kista.tradingcore.broker.application.service.BrokerConnectionTesters;
import com.kista.tradingcore.broker.domain.model.BrokerAccountVerification;
import com.kista.shared.kernel.ApiKeyExpirySource;
import com.kista.shared.kernel.Broker;
import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.account.domain.model.Account;
import com.kista.tradingcore.account.domain.model.RegisterAccountCommand;
import com.kista.tradingcore.account.domain.model.UpdateAccountCommand;
import com.kista.tradingcore.account.domain.model.UpdateCredentialsCommand;
import com.kista.tradingcore.account.application.port.output.AccountPort;
import com.kista.tradingcore.account.application.port.output.AccountOpenOrderCancelPort;
import com.kista.tradingcore.account.application.port.output.BrokerEnabledPort;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.modulith.NamedInterface;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

@Slf4j
@Service
@RequiredArgsConstructor
@Transactional
@NamedInterface("api")
public class AccountService {

    private static final int MAX_ACCOUNTS_PER_USER = 10;

    private final AccountPort accountPort;
    private final BrokerConnectionTesters connectionTesters; // 증권사별 연결테스트 라우터
    private final BrokerEnabledPort brokerEnabledPort; // 증권사 신규 등록 허용 여부 (root ops RuntimeSettingsService가 구현)
    private final AccountTokenEvictionPort accountTokenEvictionPort; // 키 교체·탈퇴 시 증권사 토큰 캐시(Meritz DB) 제거
    private final AccountOpenOrderCancelPort openOrderCancelPort; // 계좌 삭제 전 미체결 주문 취소 (trading이 구현)
    private final AccountDeletionWriter deletionWriter; // 계좌 삭제 DB 쓰기 (취소 HTTP를 트랜잭션 밖에 두기 위해 분리)
    private final Clock clock; // API 키 만료일 계산·입력 검증 기준 시각

    @Transactional(propagation = Propagation.NOT_SUPPORTED) // Toss accountSeq 조회 HTTP 호출 포함 — 트랜잭션 없이 실행 (단건 저장은 JPA auto-commit)
    public Account register(UUID userId, RegisterAccountCommand cmd) {
        // broker 미지정 시 MOCK 기본값 적용 후 신규 등록 정책을 확인한다.
        Broker broker = brokerOrDefault(cmd.broker());
        requireBrokerEnabled(broker);
        // 사용자 입력 만료일은 증권사 검증 호출 전에 거른다
        Instant manual = manualExpiry(broker, cmd.apiKeyExpiresOn());
        String nickname = requireNickname(cmd.nickname());

        // MOCK은 서버가 합성 자격증명 생성, 키 전용 브로커(계좌번호 없음)는 키만, 그 외 브로커는 계좌번호 필수
        String accountNo = cmd.accountNo();
        String appKey = cmd.appKey();
        String secretKey = cmd.secretKey();
        if (broker == Broker.MOCK) {
            // 요청에 와도 무시한다 — 검증하지 않는 값이라 받으면 남의 실계좌 번호를 먼저 차지해 등록을 막을 수 있다
            accountNo = generateMockAccountNo();
            appKey = "MOCK";
            secretKey = "MOCK";
        } else if (broker.isKeyOnlyCredentials()) {
            accountNo = null; // 메리츠는 앱키에 계좌가 묶여 계좌번호를 받지 않는다 — 요청에 와도 무시(저장 안 함)
            if (appKey == null || appKey.isBlank() || secretKey == null || secretKey.isBlank()) {
                throw new IllegalArgumentException("API 키와 시크릿은 필수입니다.");
            }
        } else if (accountNo == null || accountNo.isBlank()) {
            throw new IllegalArgumentException("계좌번호는 필수입니다.");
        }
        // 람다 캡처를 위한 effectively-final 복사본 (accountNo는 위 분기에서 재할당됨)
        final String resolvedAccountNo = accountNo;

        if (accountPort.countByUserId(userId) >= MAX_ACCOUNTS_PER_USER) {
            throw new IllegalStateException("계좌는 최대 " + MAX_ACCOUNTS_PER_USER + "개까지 등록할 수 있습니다.");
        }
        // 전역 중복 체크 (크로스-유저, 해시 기반) — 키 전용 증권사는 앱키, 그 외 계좌번호
        String dedupeKey = Account.dedupeKeyOf(broker, resolvedAccountNo, appKey);
        if (accountPort.existsByDedupeKey(dedupeKey)) {
            throw new Account.DuplicateAccountException(dedupeKey);
        }
        // 동일 사용자 중복 체크 (V11 이전 NULL-hash 기존 레코드 대비 fallback) — 키 전용 계좌는 accountNo null이라 null-safe 비교
        if (resolvedAccountNo != null) {
            accountPort.findByUserId(userId).stream()
                    .filter(a -> resolvedAccountNo.equals(a.accountNo()))
                    .findAny()
                    .ifPresent(a -> { throw new Account.DuplicateAccountException(resolvedAccountNo); });
        }
        // 증권사별 자격증명+계좌 검증 — Toss: accountSeq
        BrokerAccountVerification verified = connectionTesters.of(broker)
                .verifyAccount(appKey, secretKey, accountNo);
        // 만료일 결정 — 토스·메리츠는 입력값 또는 +1년, 그 외 없음
        Instant apiKeyExpiresAt = switch (broker.getApiKeyExpirySource()) {
            case ESTIMATED -> manual != null ? manual : estimatedExpiry();
            case NONE -> null;
        };

        Account account = new Account(
                null, userId, nickname,
                accountNo, appKey, secretKey,
                verified.brokerAccountCode(),
                broker,
                null,    // createdAt — DB에서 자동 설정
                apiKeyExpiresAt
        );
        Account saved = saveUnique(account);
        log.info("[accountId={}] [userId={}] 계좌 등록: broker={}", saved.id(), userId, broker);
        return saved;
    }

    private static final int MAX_NICKNAME_LENGTH = 100; // accounts.nickname 컬럼 길이
    private static final String DEDUPE_UNIQUE_INDEX = "uq_accounts_account_no_hash"; // accounts.account_no_hash(중복 판정 키 해시) 부분 unique 인덱스

    public Account update(UUID accountId, UUID requesterId, UpdateAccountCommand cmd) {
        Account account = accountPort.requireOwnedAccount(accountId, requesterId);
        // 수정 요청은 등록 전용 제약(@Pattern 계좌번호 등) 때문에 @Valid 없이 받는다 — 별명은 여기서 확인
        String nickname = requireNickname(cmd.nickname());
        Instant manual = manualExpiry(account.broker(), cmd.apiKeyExpiresOn());
        Account renamed = account.withNickname(nickname);
        // 만료일 입력이 있을 때만 교체 — null이면 기존 값 유지
        return accountPort.save(manual != null ? renamed.withApiKeyExpiresAt(manual) : renamed);
    }

    // 계좌 API 키 교체 — 소유권 → 연결 테스트 통과 시 저장·만료일 갱신. 실패 시 BrokerCredentialException(422)
    @Transactional(propagation = Propagation.NOT_SUPPORTED) // 증권사 검증 HTTP 포함 — 트랜잭션 없이 실행(단건 저장은 JPA auto-commit)
    public Account updateCredentials(UUID accountId, UUID requesterId, UpdateCredentialsCommand cmd) {
        Account account = accountPort.requireOwnedAccount(accountId, requesterId);
        if (account.broker() == Broker.MOCK) {
            throw new IllegalArgumentException("모의계좌는 API 키를 바꿀 수 없습니다.");
        }
        // 사용자 입력 만료일은 증권사 검증 호출 전에 거른다
        Instant manual = manualExpiry(account.broker(), cmd.apiKeyExpiresOn());
        // 메리츠는 앱키가 곧 중복 판정 키 — 다른 계좌가 이미 쓰는 키면 거부(같은 키 재입력은 허용)
        if (account.broker().isKeyOnlyCredentials() && !cmd.appKey().equals(account.appKey())
                && accountPort.existsByDedupeKey(cmd.appKey())) {
            throw new Account.DuplicateAccountException(cmd.appKey());
        }
        // 키 교체는 신규 등록이 아니라 requireBrokerEnabled를 적용하지 않는다 — 저장된 계좌 소유까지 검증
        connectionTesters.of(account.broker())
                .verifyRegistered(cmd.appKey(), cmd.secretKey(),
                        new BrokerConnectionTestPort.RegisteredAccount(account.accountNo(), account.brokerAccountCode()));
        // 증권사 확인(HTTP)이 도는 동안 바뀐 별명·만료일을 옛 값으로 되돌리지 않도록 저장 직전에 다시 읽는다
        Account latest = accountPort.requireOwnedAccount(accountId, requesterId);
        // 만료일 결정 — 만료일을 계산하는 증권사(토스·메리츠)는 입력값 → 새 앱키면 다시 계산 → 같은 키면 유지, 그 외 기존 값
        Instant apiKeyExpiresAt = switch (latest.broker().getApiKeyExpirySource()) {
            case ESTIMATED -> manual != null ? manual
                    : !cmd.appKey().equals(latest.appKey()) ? estimatedExpiry() : latest.apiKeyExpiresAt();
            case NONE -> latest.apiKeyExpiresAt();
        };
        Account saved = saveUnique(latest.withCredentials(
                cmd.appKey(), cmd.secretKey(), latest.brokerAccountCode(), apiKeyExpiresAt));
        accountTokenEvictionPort.evict(List.of(accountId)); // 옛 키로 발급된 Meritz 토큰 캐시 제거(Toss는 client_id 키라 새 키가 곧 새 캐시)
        log.info("[accountId={}] 계좌 키 교체: broker={}", accountId, account.broker());
        return saved;
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED) // 증권사 주문 취소 HTTP 포함 — DB 쓰기는 AccountDeletionWriter 짧은 트랜잭션
    public void delete(UUID accountId, UUID requesterId) {
        Account account = accountPort.requireOwnedAccount(accountId, requesterId);
        // 미체결 주문을 먼저 정리 — 하나라도 증권사 취소에 실패하면 삭제하지 않는다(삭제된 계좌의 주문이 증권사에 남지 않도록)
        if (openOrderCancelPort.cancelOpenOrders(account) > 0) {
            throw new IllegalStateException("증권사 주문 취소에 실패한 주문이 있어 계좌를 삭제할 수 없습니다. 잠시 후 다시 시도하시기 바랍니다.");
        }
        deletionWriter.delete(accountId, account.userId());
        log.info("[accountId={}] 계좌 삭제: requesterId={}", accountId, requesterId);
    }

    // 사용자 탈퇴 정리 — 증권사 토큰 하드 삭제 + 계좌 일괄 소프트 삭제 (호출자 트랜잭션 합류)
    public void deleteAllByUserId(UUID userId) {
        // 소프트 삭제 후엔 @SQLRestriction이 계좌를 숨기므로 토큰 대상 ID를 먼저 확보한다
        List<UUID> accountIds = accountPort.findByUserId(userId).stream().map(Account::id).toList();
        accountTokenEvictionPort.evict(accountIds);
        accountPort.deleteByUserId(userId);
    }

    // 탈퇴 30일 뒤 — 지운 계좌의 별칭을 비식별화한다 (호출자 트랜잭션 합류)
    public void anonymizeDeletedByUserId(UUID userId) {
        accountPort.anonymizeDeletedByUserId(userId);
    }

    @Transactional(readOnly = true)
    public List<Account> listByUser(UUID userId) {
        return accountPort.findByUserId(userId);
    }

    // 내 계좌 단건 조회 — 없으면 NoSuchElementException(404), 남의 계좌면 SecurityException(403)
    @Transactional(readOnly = true)
    public Account getOwned(UUID accountId, UUID requesterId) {
        return accountPort.requireOwnedAccount(accountId, requesterId);
    }

    // 등록 전 사전 검증 — 어느 계좌의 토큰 캐시도 건드리지 않는다. 실패 시 BrokerCredentialException throw
    @Transactional(propagation = Propagation.NOT_SUPPORTED) // 외부 API 호출 — 트랜잭션 불필요
    public void test(Broker requestedBroker, String appKey, String appSecret) {
        Broker broker = brokerOrDefault(requestedBroker); // 미지정 시 MOCK — 등록(register)과 같은 기본값
        requireBrokerEnabled(broker);
        connectionTesters.of(broker).verifyCredentials(appKey, appSecret);
    }

    // broker 미지정 기본값(MOCK — 증권사 연동 없는 모의계좌) — 등록·연결 테스트 공용
    private static Broker brokerOrDefault(Broker broker) {
        return broker != null ? broker : Broker.MOCK;
    }

    private void requireBrokerEnabled(Broker broker) {
        // 연결 검증 전에 차단해 비활성 증권사 자격증명이 외부 API로 전달되지 않게 한다.
        if (!brokerEnabledPort.enabled(broker)) {
            throw new IllegalArgumentException(broker.getLabel() + " 신규 계좌 등록이 비활성화되어 있습니다."); // 사용자 노출 문구 — enum 코드 대신 한국어 라벨
        }
    }

    // 사용자 입력 만료일(KST 날짜) → KST 자정 Instant — 만료일을 계산하는 증권사(토스·메리츠)만 허용. 만료일 당일은 ApiKeyExpiry가 EXPIRED로 보므로 KST 내일부터 받는다
    private @Nullable Instant manualExpiry(Broker broker, @Nullable LocalDate expiresOn) {
        if (expiresOn == null) return null;
        if (broker.getApiKeyExpirySource() != ApiKeyExpirySource.ESTIMATED) {
            throw new IllegalArgumentException("이 거래소는 API 키 만료일을 직접 바꿀 수 없습니다.");
        }
        if (!expiresOn.isAfter(LocalDate.now(clock.withZone(TimeZones.KST)))) {
            throw new IllegalArgumentException("API 키 만료일은 내일 이후여야 합니다.");
        }
        return expiresOn.atStartOfDay(TimeZones.KST).toInstant();
    }

    // 실제 발급일을 알 수 없는 증권사의 만료 시각 — 지금(KST) + 1년(유효기간 1년)
    private Instant estimatedExpiry() {
        return ZonedDateTime.now(clock).withZoneSameInstant(TimeZones.KST).plusYears(1).toInstant();
    }

    // MOCK 계좌 등록용 합성 계좌번호 생성 — XXXXXXXX-XX 형식으로 만들어 기존 표시·마스킹 로직과 호환
    // 충돌 시(전역 유니크 제약) 재시도 — 공간이 넓어(10^10) 실질적으로 1회 안에 끝나지만 방어적으로 유한 재시도한다
    private String generateMockAccountNo() {
        for (int attempt = 0; attempt < 10; attempt++) {
            int digits = ThreadLocalRandom.current().nextInt(100_000_000);
            int suffix = ThreadLocalRandom.current().nextInt(100);
            String candidate = "%08d-%02d".formatted(digits, suffix);
            if (!accountPort.existsByDedupeKey(candidate)) return candidate;
        }
        throw new IllegalStateException("모의계좌 번호를 생성하지 못했습니다.");
    }

    // 별명 필수·길이 확인 — 앞뒤 공백을 뺀 값을 돌려준다
    private static String requireNickname(String nickname) {
        if (nickname == null || nickname.isBlank()) {
            throw new IllegalArgumentException("계좌 별명은 필수입니다.");
        }
        String stripped = nickname.strip();
        if (stripped.length() > MAX_NICKNAME_LENGTH) {
            throw new IllegalArgumentException("계좌 별명은 " + MAX_NICKNAME_LENGTH + "자 이하여야 합니다.");
        }
        return stripped;
    }

    // 사전 중복 검사와 저장 사이에 다른 요청이 같은 계좌를 넣은 경합 — dedupe unique 위반만 409로, 그 외 무결성 위반은 그대로 전파
    private Account saveUnique(Account account) {
        try {
            return accountPort.save(account);
        } catch (DataIntegrityViolationException e) {
            String cause = e.getMostSpecificCause().getMessage();
            if (cause == null || !cause.contains(DEDUPE_UNIQUE_INDEX)) throw e;
            throw new Account.DuplicateAccountException(account.dedupeKey());
        }
    }
}
