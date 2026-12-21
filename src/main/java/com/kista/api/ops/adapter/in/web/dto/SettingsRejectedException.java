package com.kista.api.ops.adapter.in.web.dto;

import com.kista.shared.platform.web.ProblemDetailMappings;
import com.kista.shared.platform.web.ProblemDetailMappings.FieldRejection;

import java.util.List;

// 운영 설정 요청 → 도메인 변환에서 찾은 칸별 거절 묶음 — OpsProblemDetails가 400 fieldErrors로 응답한다.
// 도메인이 필드 하나를 거절하는 trading FieldRejectedException과 달리 화면이 모든 칸을 한 번에 고치도록 여러 건을 모은다
public class SettingsRejectedException extends RuntimeException {

    private final List<FieldRejection> rejections; // 경로(strategies[VR].fields.bandWidth 등)와 거절 문장

    public SettingsRejectedException(List<FieldRejection> rejections) {
        super(ProblemDetailMappings.FIELD_ERRORS_SUMMARY);
        this.rejections = List.copyOf(rejections);
    }

    public List<FieldRejection> rejections() {
        return rejections;
    }
}
