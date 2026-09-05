package com.booksy.catalog.dto;

public record ResourceTypeDto(Long id, Long businessId, String name, Integer quantity, Boolean isActive) {}
