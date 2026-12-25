package com.kista.tradingcore.trading.adapter.in.web;

import com.kista.tradingcore.trading.domain.model.OrderCancelException;
import com.kista.tradingcore.trading.application.service.OrderCancelService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static com.kista.shared.support.WebMvcTestSupport.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(OrderCancelController.class)
@Execution(ExecutionMode.SAME_THREAD)
class OrderCancelControllerTest {

    @Autowired MockMvc mockMvc;

    @MockitoBean OrderCancelService orderCancelService;

    private static final UUID ORDER_ID = UUID.fromString("00000000-0000-0000-0000-000000000099");

    @Test
    void cancelOrder_success_returns204() throws Exception {
        doNothing().when(orderCancelService).cancelOrder(any(), any());

        mockMvc.perform(delete("/api/orders/{orderId}", ORDER_ID)
                        .with(csrf()).with(authentication(userToken(DEV_USER_UUID))))
                .andExpect(status().isNoContent()); // 204

        verify(orderCancelService).cancelOrder(ORDER_ID, DEV_USER_UUID); // 둘 다 UUID라 자리가 바뀌어도 컴파일된다
    }

    @Test
    void cancelOrder_notCancellable_returns409() throws Exception {
        doThrow(new OrderCancelException("취소 가능한 상태가 아닙니다."))
                .when(orderCancelService).cancelOrder(any(), any());

        mockMvc.perform(delete("/api/orders/{orderId}", ORDER_ID)
                        .with(csrf()).with(authentication(userToken(DEV_USER_UUID))))
                .andExpect(status().isConflict()); // 409
    }
}
