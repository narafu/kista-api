package com.kista.api.admin.application.port.output;

import com.kista.api.admin.domain.model.AdminPrivacyBaseQuery;
import com.kista.api.admin.domain.model.PrivacyBaseCreateResult;
import com.kista.shared.contract.privacy.FidaOrderRequest;
import com.kista.shared.contract.privacy.PrivacyBaseUpdateRequest;
import com.kista.shared.contract.privacy.PrivacyOrderAddRequest;
import com.kista.shared.contract.privacy.PrivacyOrderUpdateRequest;
import com.kista.shared.contract.privacy.PrivacyTradeBaseResponse;

import java.util.List;
import java.util.UUID;

// admin이 정의하는 privacy 기준 매매표 조회+쓰기 포트 — PrivacyQueryHttpAdapter가 내부 API로 구현
public interface PrivacyQueryPort {
    // 정렬 release_date DESC, id DESC — cycleBoundary·yearlyReset은 종목 전체 이력 기준으로 채워 온다
    List<PrivacyTradeBaseResponse> findBases(AdminPrivacyBaseQuery query);

    // FIDA 오류 대응 수동 등록 — 기존 POST /api/internal/fida-orders(FidaOrderController) 재사용.
    // 응답 body(FidaOrderResponse)엔 created 플래그가 없어(id echo만) HTTP 상태코드(201/200)로 판정한다.
    PrivacyBaseCreateResult createBase(FidaOrderRequest command);

    PrivacyTradeBaseResponse updateBase(UUID baseId, PrivacyBaseUpdateRequest command);

    PrivacyTradeBaseResponse updateOrder(UUID baseId, UUID orderId, PrivacyOrderUpdateRequest command);

    PrivacyTradeBaseResponse addOrder(UUID baseId, PrivacyOrderAddRequest command);

    PrivacyTradeBaseResponse deleteOrder(UUID baseId, UUID orderId);
}
