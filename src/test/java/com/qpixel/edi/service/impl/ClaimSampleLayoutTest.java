package com.qpixel.edi.service.impl;

import com.qpixel.edi.dto.DocumentLayout;
import com.qpixel.edi.entity.DocumentType;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.junit.jupiter.api.Test;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Opt-in acceptance check: private real-world documents are never committed as fixtures. */
class ClaimSampleLayoutTest {
    @Test
    void extractsEveryPageWithoutAssumingClaimFormatOrSequence() throws Exception {
        String fixture = System.getenv("CLAIM_SAMPLE_PDF");
        assumeTrue(fixture != null && !fixture.isBlank(), "Set CLAIM_SAMPLE_PDF to exercise the complete claim bundle");
        Path original = Path.of(fixture);
        int pages;
        try (PDDocument document = PDDocument.load(original.toFile())) { pages = document.getNumberOfPages(); }
        QuickExtractionServiceImpl extractor = new QuickExtractionServiceImpl("", "nep+eng", 300, 20);
        try {
            var result = extractor.quickExtract(original, UUID.randomUUID(), DocumentType.MISCELLANEOUS);
            var layout = (DocumentLayout) result.getFields().get("layout").getValue();
            assertEquals(pages, layout.pages().size());
            for (int i = 0; i < pages; i++) {
                var page = layout.pages().get(i);
                assertEquals(i + 1, page.page());
                assertEquals("recursive-whitespace-cuts", page.readingOrderMethod());
                for (var line : page.lines()) for (var word : line.words()) {
                    assertTrue(Double.isFinite(word.x() + word.y() + word.width() + word.height()));
                    assertTrue(word.x() >= 0 && word.y() >= 0);
                    assertTrue(word.x() + word.width() <= 1.00001 && word.y() + word.height() <= 1.00001);
                }
            }
            String output = System.getenv("CLAIM_LAYOUT_OUTPUT");
            if (output != null) {
                Path target = Path.of(output); Files.createDirectories(target.getParent());
                Files.writeString(target, new tools.jackson.databind.ObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsString(result));
            }
            System.out.println("CLAIM_LAYOUT_PAGES=" + pages);
            System.out.println("CLAIM_LAYOUT_WORDS=" + layout.pages().stream().flatMap(p -> p.lines().stream()).flatMap(l -> l.words().stream()).count());
            System.out.println("CLAIM_LAYOUT_TABLE_CANDIDATES=" + layout.pages().stream().mapToInt(p -> p.tables().size()).sum());
        } finally { extractor.destroy(); }
    }
}
