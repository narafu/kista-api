package com.kista.api.ops.domain.model;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.NullMarked;

@NullMarked
@Schema(name = "BenchmarkFieldResponse") // 스키마 이름은 kista-ui 생성 타입 계약
public record BenchmarkFieldSettings<T>(
        @Schema(description = "허용 값 목록")
        List<T> allowedValues,
        @Schema(description = "비교 기본값")
        T defaultValue
) {
    public BenchmarkFieldSettings {
        allowedValues = List.copyOf(Objects.requireNonNull(allowedValues, "allowedValues"));
        Objects.requireNonNull(defaultValue, "defaultValue");

        // 기본값은 반드시 허용 목록에 포함되어야 한다.
        if (allowedValues.isEmpty() || allowedValues.stream().noneMatch(v -> Objects.equals(v, defaultValue))) {
            throw new IllegalArgumentException("기본값은 허용 값 목록에 포함되어야 합니다.");
        }
    }
}
