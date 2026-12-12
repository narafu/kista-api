package com.kista.api.finance.domain.model;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.modulith.NamedInterface;

@Getter
@RequiredArgsConstructor
@NamedInterface("api")
public enum Market {
    DOMESTIC("국내"),
    GLOBAL("해외");

    private final String label;
}
