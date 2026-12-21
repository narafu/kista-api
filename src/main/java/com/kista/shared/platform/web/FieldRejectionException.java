package com.kista.shared.platform.web;

import com.kista.shared.platform.web.ProblemDetailMappings.FieldRejection;

import java.util.List;

// Bean Validation 밖에서(요청 → 도메인 변환 중) 찾은 필드별 거절 — Bean Validation 위반과 같은 400 fieldErrors 응답이 된다.
// 화면이 오류를 해당 칸에 붙일 수 있게 경로(field)를 함께 싣는다. detail은 요약 문장 고정(ProblemDetailMappings.fieldProblem)
public class FieldRejectionException extends RuntimeException {

    private final List<FieldRejection> rejections;

    public FieldRejectionException(List<FieldRejection> rejections) {
        super(ProblemDetailMappings.FIELD_ERRORS_SUMMARY);
        this.rejections = List.copyOf(rejections);
    }

    public List<FieldRejection> rejections() {
        return rejections;
    }
}
