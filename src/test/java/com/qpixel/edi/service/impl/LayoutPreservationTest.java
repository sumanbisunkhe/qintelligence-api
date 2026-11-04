package com.qpixel.edi.service.impl;

import com.qpixel.edi.dto.DocumentLayout;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.graphics.state.RenderingMode;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.awt.Color;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class LayoutPreservationTest {
    @TempDir Path temporary;

    @Test
    void plainTextPreservesIndentationColumnsAndPageBreaks() {
        var layout = new DocumentLayout("normalized-top-left", List.of(
                new DocumentLayout.Page(1, 1000, 1400, "OCR", List.of(
                        new DocumentLayout.Line("नाम: सीता", .10, .10, .20, .02, .9),
                        new DocumentLayout.Line("Age: २१", .60, .10, .20, .02, .9),
                        new DocumentLayout.Line("    More text", .10, .15, .25, .02, .9))),
                new DocumentLayout.Page(2, 1000, 1400, "OCR", List.of(
                        new DocumentLayout.Line("Second page", .10, .10, .25, .02, .9)))));
        String text = LayoutTextFormatter.format(layout);
        assertTrue(text.startsWith("    "));
        assertTrue(text.contains("नाम: सीता"));
        assertTrue(text.matches("(?s).*नाम: सीता {2,}Age: २१.*"));
        assertTrue(text.contains("\n\n[PAGE_BREAK]\n\n"));
        assertTrue(text.contains("    More text"));
    }

    @Test
    void searchableCopyRetainsPixelsAndFindsNepaliAndEnglish() throws Exception {
        assumeTrue(Files.exists(Path.of("/Library/Fonts/Arial Unicode.ttf")));
        Path original = temporary.resolve("original.pdf");
        Path searchable = temporary.resolve("searchable.pdf");
        try (PDDocument document = new PDDocument()) {
            PDPage page = new PDPage(new PDRectangle(400, 600));
            page.setRotation(90);
            document.addPage(page);
            try (PDPageContentStream stream = new PDPageContentStream(document, page)) {
                stream.setNonStrokingColor(Color.BLUE);
                stream.addRect(50, 100, 250, 200); stream.fill();
                stream.beginText(); stream.setFont(PDType1Font.HELVETICA, 12);
                stream.setRenderingMode(RenderingMode.NEITHER);
                stream.newLineAtOffset(20, 580); stream.showText("STALE OCR"); stream.endText();
            }
            document.save(original.toFile());
        }
        byte[] originalBytes = Files.readAllBytes(original);
        var layout = new DocumentLayout("normalized-top-left", List.of(new DocumentLayout.Page(1, 600, 400, "OCR",
                List.of(new DocumentLayout.Line("नेपाल English १२३", .1, .1, .6, .04, .95)))));
        new SearchablePdfService("").write(original, layout, searchable);
        assertArrayEquals(originalBytes, Files.readAllBytes(original));
        try (PDDocument before = PDDocument.load(original.toFile()); PDDocument after = PDDocument.load(searchable.toFile())) {
            String text = new PDFTextStripper().getText(after);
            assertTrue(text.contains("नेपाल"), text);
            assertTrue(text.contains("English"), text);
            assertFalse(text.contains("STALE OCR"));
            var a = new PDFRenderer(before).renderImageWithDPI(0, 72);
            var b = new PDFRenderer(after).renderImageWithDPI(0, 72);
            assertEquals(a.getWidth(), b.getWidth()); assertEquals(a.getHeight(), b.getHeight());
            assertArrayEquals(a.getRGB(0, 0, a.getWidth(), a.getHeight(), null, 0, a.getWidth()),
                    b.getRGB(0, 0, b.getWidth(), b.getHeight(), null, 0, b.getWidth()));
        }
    }
}
