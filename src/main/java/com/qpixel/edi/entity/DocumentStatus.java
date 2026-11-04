package com.qpixel.edi.entity;

import java.util.Arrays;

public enum DocumentStatus {
    DRAFT,
    UPLOADED,
    QUEUED,
    PREPROCESSING,
    VALIDATING,
    COMPLETED,
    REVIEW_REQUIRED,
    FAILED;

    public static DocumentStatus fromValue(String value) {
        if (value == null || value.isBlank()) {
            return UPLOADED;
        }
        return Arrays.stream(values())
                .filter(status -> status.name().equalsIgnoreCase(value)
                        || status.name().replace('_', ' ').equalsIgnoreCase(value)
                        || status.name().replace('_', '-').equalsIgnoreCase(value))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unsupported document status: " + value));
    }

    public String toValue() {
        return name();
    }
}
