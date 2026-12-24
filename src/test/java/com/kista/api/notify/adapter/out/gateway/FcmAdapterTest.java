package com.kista.api.notify.adapter.out.gateway;

import com.google.firebase.messaging.BatchResponse;
import com.google.firebase.messaging.FirebaseMessaging;
import com.google.firebase.messaging.FirebaseMessagingException;
import com.google.firebase.messaging.MessagingErrorCode;
import com.google.firebase.messaging.MulticastMessage;
import com.google.firebase.messaging.SendResponse;
import com.kista.api.notify.adapter.out.persistence.FcmDeviceTokenStore;
import com.kista.api.notify.domain.model.NotificationRecipient;
import com.kista.api.user.domain.model.User;
import com.kista.shared.kernel.NotificationChannel;
import com.kista.api.support.DomainFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class FcmAdapterTest {

    @Mock FcmDeviceTokenStore fcmDeviceTokenStore;
    @Mock FirebaseMessaging firebaseMessaging;

    FcmAdapter adapter;

    static NotificationRecipient user(UUID id) {
        return DomainFixtures.recipientOf(DomainFixtures.activeUser(id, NotificationChannel.FCM));
    }

    @BeforeEach
    void setUp() {
        adapter = new FcmAdapter(fcmDeviceTokenStore, Optional.of(firebaseMessaging));
    }

    @Test
    void send_noTokens_skips() {
        UUID userId = UUID.randomUUID();
        when(fcmDeviceTokenStore.findTokensByUserId(userId)).thenReturn(List.of());

        adapter.notifyApproved(user(userId));

        // 토큰 없으면 FirebaseMessaging 미호출
        verifyNoInteractions(firebaseMessaging);
    }

    @Test
    void send_firebaseEmpty_skips() {
        FcmAdapter noFirebaseAdapter = new FcmAdapter(fcmDeviceTokenStore, Optional.empty());
        UUID userId = UUID.randomUUID();

        noFirebaseAdapter.notifyApproved(user(userId));

        verifyNoInteractions(fcmDeviceTokenStore);
    }

    @Test
    void 승인_알림을_전송한다() throws Exception {
        UUID userId = UUID.randomUUID();
        when(fcmDeviceTokenStore.findTokensByUserId(userId)).thenReturn(List.of("token-1"));
        BatchResponse batchResponse = mock(BatchResponse.class);
        when(batchResponse.getResponses()).thenReturn(List.of());
        when(firebaseMessaging.sendEachForMulticast(any(MulticastMessage.class))).thenReturn(batchResponse);

        adapter.notifyApproved(user(userId));

        verify(firebaseMessaging).sendEachForMulticast(any(MulticastMessage.class));
    }

    @Test
    void 무효_토큰_오류만_삭제하고_일시_실패와_성공은_토큰을_남긴다() throws Exception {
        UUID userId = UUID.randomUUID();
        when(fcmDeviceTokenStore.findTokensByUserId(userId)).thenReturn(List.of("ok", "expired", "transient", "no-code"));
        // 응답 mock을 먼저 만든다 — thenReturn 인자 안에서 다른 mock을 stub하면 UnfinishedStubbingException
        List<SendResponse> responses = List.of(
                success(), failure(MessagingErrorCode.UNREGISTERED), failure(MessagingErrorCode.UNAVAILABLE), failure(null));
        BatchResponse batchResponse = mock(BatchResponse.class);
        when(batchResponse.getResponses()).thenReturn(responses);
        when(firebaseMessaging.sendEachForMulticast(any(MulticastMessage.class))).thenReturn(batchResponse);

        adapter.notifyApproved(user(userId));

        // UNREGISTERED만 삭제 — 일시 장애(UNAVAILABLE)·코드 없음은 유지
        verify(fcmDeviceTokenStore).delete(userId, "expired");
        verify(fcmDeviceTokenStore, never()).delete(userId, "ok");
        verify(fcmDeviceTokenStore, never()).delete(userId, "transient");
        verify(fcmDeviceTokenStore, never()).delete(userId, "no-code");
    }

    @Test
    void 토큰과_FID에_함께_보내고_무효인_쪽만_지운다() throws Exception {
        UUID userId = UUID.randomUUID();
        when(fcmDeviceTokenStore.findTokensByUserId(userId)).thenReturn(List.of("bad-token", "token"));
        when(fcmDeviceTokenStore.findFidsByUserId(userId)).thenReturn(List.of("fid", "bad-fid"));
        // 응답은 토큰 → FID 순서로 온다
        List<SendResponse> responses = List.of(
                failure(MessagingErrorCode.UNREGISTERED), success(), success(), failure(MessagingErrorCode.UNREGISTERED));
        BatchResponse batchResponse = mock(BatchResponse.class);
        when(batchResponse.getResponses()).thenReturn(responses);
        when(firebaseMessaging.sendEachForMulticast(any(MulticastMessage.class))).thenReturn(batchResponse);

        adapter.notifyApproved(user(userId));

        verify(fcmDeviceTokenStore).delete(userId, "bad-token");
        verify(fcmDeviceTokenStore).deleteInstallation(userId, "bad-fid");
        verify(fcmDeviceTokenStore, never()).delete(userId, "token");
        verify(fcmDeviceTokenStore, never()).deleteInstallation(userId, "fid");
    }

    @Test
    void FID만_있어도_전송한다() throws Exception {
        UUID userId = UUID.randomUUID();
        when(fcmDeviceTokenStore.findFidsByUserId(userId)).thenReturn(List.of("fid"));
        BatchResponse batchResponse = mock(BatchResponse.class);
        when(batchResponse.getResponses()).thenReturn(List.of());
        when(firebaseMessaging.sendEachForMulticast(any(MulticastMessage.class))).thenReturn(batchResponse);

        adapter.notifyApproved(user(userId));

        verify(firebaseMessaging).sendEachForMulticast(any(MulticastMessage.class));
    }

    private static SendResponse success() {
        SendResponse response = mock(SendResponse.class);
        when(response.isSuccessful()).thenReturn(true);
        return response;
    }

    private static SendResponse failure(MessagingErrorCode code) {
        FirebaseMessagingException exception = mock(FirebaseMessagingException.class);
        when(exception.getMessagingErrorCode()).thenReturn(code);
        SendResponse response = mock(SendResponse.class);
        when(response.isSuccessful()).thenReturn(false);
        when(response.getException()).thenReturn(exception);
        return response;
    }
}
