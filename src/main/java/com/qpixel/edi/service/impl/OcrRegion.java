package com.qpixel.edi.service.impl;

/** Page coordinates are fractions of the original rendered page; page numbers start at 1. */
record OcrRegion(int page, String name, double x, double y, double width, double height, int psm) {
    OcrRegion {
        if (page < 1 || name == null || name.isBlank() || !Double.isFinite(x) || !Double.isFinite(y)
                || !Double.isFinite(width) || !Double.isFinite(height)
                || x < 0 || y < 0 || width <= 0 || height <= 0 || x + width > 1 || y + height > 1
                || !java.util.Set.of(6, 7, 8, 11, 13).contains(psm)) {
            throw new IllegalArgumentException("Invalid OCR region: " + name);
        }
    }
}
