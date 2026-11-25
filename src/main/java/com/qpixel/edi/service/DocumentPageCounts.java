package com.qpixel.edi.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import tools.jackson.databind.ObjectMapper;

public record DocumentPageCounts(Integer pages, Integer toReview) {
    public static DocumentPageCounts read(ObjectMapper mapper, String jsonPath, Integer pageCount) {
        if (jsonPath != null) {
            try {
                var fields = mapper.readTree(Files.readString(Path.of(jsonPath))).path("fields");
                var pages = fields.path("reviewedLayout").path("value").path("pages");
                if (!pages.isArray() || pages.isEmpty()) {
                    pages = fields.path("layout").path("value").path("pages");
                }
                if (pages.isArray() && !pages.isEmpty()) {
                    var marks = fields.path("pageReviews").path("value");
                    int remaining = 0;
                    for (var page : pages) {
                        if (!marks.hasNonNull(page.path("page").asText())) remaining++;
                    }
                    return new DocumentPageCounts(pageCount != null && pageCount > 0 ? pageCount : pages.size(), remaining);
                }
            } catch (IOException | RuntimeException ignored) {
                // Keep the stored total when the review data is unavailable.
            }
        }
        return new DocumentPageCounts(pageCount, null);
    }
}
