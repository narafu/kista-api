package com.kista.api.ops.adapter.in.web;

import com.kista.api.ops.adapter.in.web.dto.SettingsRejectedException;
import com.kista.shared.platform.web.ProblemDetailMappingContributor;
import com.kista.shared.platform.web.ProblemDetailMappings;
import com.kista.shared.platform.web.ProblemDetailMappings.Mapping;
import com.kista.shared.platform.web.ProblemResponder;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;

import java.util.Map;

// ops 모듈 예외의 HTTP 응답 — 공용 advice(ProblemDetailExceptionHandler)에 기여한다
@Component
class OpsProblemDetails implements ProblemDetailMappingContributor {

    @Override
    public Map<Class<? extends Exception>, Mapping> mappings() {
        return Map.of();
    }

    // 칸별 거절은 fieldErrors가 필요해 표로 못 나타낸다 — Bean Validation 400과 같은 모양
    @Override
    public Map<Class<? extends Exception>, ProblemResponder> responders() {
        return Map.of(SettingsRejectedException.class, (ex, reporter) -> ResponseEntity.badRequest()
                .body(ProblemDetailMappings.fieldProblem("Validation Failed", ((SettingsRejectedException) ex).rejections())));
    }
}
