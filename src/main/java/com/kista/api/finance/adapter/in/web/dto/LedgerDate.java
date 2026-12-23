package com.kista.api.finance.adapter.in.web.dto;

import jakarta.validation.Constraint;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.Payload;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.time.LocalDate;

// 가계부 날짜(거래일·자산 기준일·예산 적용일) 범위 — 1900-01-01 ~ 2100-12-31. 0202년 같은 오타가 저장돼
// 추이·기간 계산이 수백 구간으로 펼쳐지는 것을 막는다. null은 통과(필수 여부는 @NotNull이 본다)
@Target({ElementType.FIELD, ElementType.RECORD_COMPONENT, ElementType.PARAMETER, ElementType.TYPE_USE})
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = LedgerDate.Validator.class)
public @interface LedgerDate {

    LocalDate MIN = LocalDate.of(1900, 1, 1); // 하한(포함)
    LocalDate MAX = LocalDate.of(2100, 12, 31); // 상한(포함)

    String message() default "날짜는 1900-01-01부터 2100-12-31 사이여야 합니다.";

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};

    class Validator implements ConstraintValidator<LedgerDate, LocalDate> {
        @Override
        public boolean isValid(LocalDate value, ConstraintValidatorContext context) {
            return value == null || (!value.isBefore(MIN) && !value.isAfter(MAX));
        }
    }
}
