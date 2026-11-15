package com.booksy.catalog.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** One question a salon asks the client when they book a service. */
public record ServiceQuestion(
        @NotBlank @Size(max = 300) String text,
        Boolean required) {}
