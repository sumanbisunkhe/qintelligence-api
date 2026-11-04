package com.qpixel.edi.service.impl;

import com.qpixel.edi.entity.DocumentType;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/** Classifies the title area of the first page, rather than filenames or body references. */
public final class DocumentTypeExtractor {
    private DocumentTypeExtractor() {
    }

    private static final Pattern DRIVING_LICENSE_TITLE = Pattern.compile(
            "(?m)\\bDR[I1]V[I1]NG\\s+L[I1]CEN[CS]E(?:\\s+CARD)?\\b");
    private static final Pattern NEPALI_DRIVING_LICENSE = Pattern.compile(
            "सवारी\\s*चालक\\s*अनुमति\\s*पत्र");
    public static DocumentType extract(String rawText) {
        String text = normalize(rawText);
        if (text.isBlank()) return DocumentType.MISCELLANEOUS;

        // Require a title or Nepali title. A body mention alone must not classify
        // an unrelated claim, invoice, or correspondence as a licence.
        String header = text.lines().limit(12).collect(java.util.stream.Collectors.joining("\n"));
        boolean title = DRIVING_LICENSE_TITLE.matcher(header).find()
                || NEPALI_DRIVING_LICENSE.matcher(header).find();
        boolean supportingEvidence = text.contains("GOVERNMENT OF NEPAL")
                || text.contains("D O B")
                || text.contains("CATEGORY")
                || text.contains("CITIZENSHIP")
                || text.contains("F/H NAME")
                || text.contains("F H NAME")
                || NEPALI_DRIVING_LICENSE.matcher(text).find();
        if (title && supportingEvidence) return DocumentType.DRIVING_LICENSE;
        return DocumentType.MISCELLANEOUS;
    }

    private static String normalize(String rawText) {
        return Normalizer.normalize(rawText == null ? "" : rawText, Normalizer.Form.NFKC)
                .toUpperCase(Locale.ROOT)
                .replaceAll("[\\t ]+", " ")
                .strip();
    }
}
