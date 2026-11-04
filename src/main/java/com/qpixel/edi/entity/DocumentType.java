package com.qpixel.edi.entity;

import java.util.Arrays;

public enum DocumentType {
    MISCELLANEOUS,
    DRIVING_LICENSE;

    /**
     * Maps any incoming document type string to a known {@code DocumentType}.
     * Any other value is treated as a generic/miscellaneous document. Unknown (free-form) values are accepted
     * rather than rejected so the system can ingest any document type.
     */
    public static DocumentType fromValue(String value) {
        if (value == null || value.isBlank()) {
            return MISCELLANEOUS;
        }
        String normalized = value.replace('_', ' ').replace('-', ' ').trim();
        return Arrays.stream(values())
                .filter(type -> type.name().replace('_', ' ').equalsIgnoreCase(normalized))
                .findFirst()
                .orElse(MISCELLANEOUS);
    }

    public String toValue() {
        return name();
    }
}
