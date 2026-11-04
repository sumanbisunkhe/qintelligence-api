package com.qpixel.edi.service.impl;

import com.qpixel.edi.entity.DocumentType;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import javax.imageio.ImageIO;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.nio.file.Files;
import com.qpixel.edi.dto.DocumentLayout;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.test.util.ReflectionTestUtils;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Opt-in native check using a supplied bilingual PDF page, without keeping private fixtures. */
class BilingualOcrSmokeTest {
    @Test
    void betterModelsRecognizeBothScripts() throws Exception {
        String fixture = System.getenv("OCR_SMOKE_PDF");
        assumeTrue(fixture != null && !fixture.isBlank(), "Set OCR_SMOKE_PDF to run native bilingual OCR");
        int page = Integer.parseInt(System.getenv().getOrDefault("OCR_SMOKE_PAGE", "2")) - 1;
        QuickExtractionServiceImpl service = new QuickExtractionServiceImpl("", "nep+eng", 300, 20);
        try (PDDocument document = PDDocument.load(Path.of(fixture).toFile());
             ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            ImageIO.write(new PDFRenderer(document).renderImageWithDPI(page, 300), "png", bytes);
            var file = new MockMultipartFile("file", "page.png", "image/png", bytes.toByteArray());
            var result = service.quickExtract(file, UUID.randomUUID(), DocumentType.MISCELLANEOUS);
            String raw = result.getFields().get("rawText").getValue().toString();
            assertTrue(raw.chars().filter(c -> c >= 0x0900 && c <= 0x097f).count() >= 10);
            var layout = (DocumentLayout) result.getFields().get("layout").getValue();
            assertTrue(layout.pages().get(0).lines().size() > 0);
            String markers = System.getenv("OCR_EXPECT_NUMBER_MARKERS");
            if (markers != null) {
                for (String marker : markers.split(",")) {
                    assertTrue(layout.pages().get(0).lines().stream().anyMatch(line ->
                            line.text().replaceAll("[.,:।]", "").equals(marker)), "Missing marker " + marker);
                }
            }
            assertTrue(result.getFields().get("layoutText").getValue().toString().contains("\n"));
            String qaDirectory = System.getenv("OCR_LAYOUT_QA_DIR");
            if (qaDirectory != null) {
                Path qa = Path.of(qaDirectory); Files.createDirectories(qa);
                Path original = qa.resolve("original.pdf");
                try (PDDocument selected = new PDDocument()) {
                    selected.importPage(document.getPage(page)); selected.save(original.toFile());
                }
                Path searchable = qa.resolve("searchable.pdf");
                new SearchablePdfService("").write(original, layout, searchable);
                try (PDDocument output = PDDocument.load(searchable.toFile())) {
                    String selectable = new PDFTextStripper().getText(output);
                    assertTrue(selectable.chars().filter(c -> c >= 0x0900 && c <= 0x097f).count() >= 10);
                    assertTrue(selectable.contains("English") || selectable.chars().filter(c -> c >= 'a' && c <= 'z').count() >= 10);
                    var expected = new PDFRenderer(document).renderImageWithDPI(page, 100);
                    var actual = new PDFRenderer(output).renderImageWithDPI(0, 100);
                    assertTrue(java.util.Arrays.equals(expected.getRGB(0, 0, expected.getWidth(), expected.getHeight(), null, 0, expected.getWidth()),
                            actual.getRGB(0, 0, actual.getWidth(), actual.getHeight(), null, 0, actual.getWidth())));
                    ImageIO.write(actual, "png", qa.resolve("searchable.png").toFile());
                }
                Files.writeString(qa.resolve("layout.json"), new tools.jackson.databind.ObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsString(layout));
                Files.writeString(qa.resolve("text.txt"), result.getFields().get("layoutText").getValue().toString());
            }
            assertTrue(raw.chars().filter(c -> c >= 'A' && c <= 'Z' || c >= 'a' && c <= 'z').count() >= 10);
            Path profile = Files.createTempFile("edi-regions-", ".json");
            try {
                Files.writeString(profile, "[{\"page\":1,\"name\":\"wholePage\",\"x\":0,\"y\":0,\"width\":1,\"height\":1,\"psm\":6}]");
                ReflectionTestUtils.setField(service, "regionsFile", profile.toString());
                ReflectionTestUtils.setField(service, "regions", null);
                String cropped = service.quickExtract(file, UUID.randomUUID(), DocumentType.MISCELLANEOUS)
                        .getFields().get("rawText").getValue().toString();
                assertTrue(cropped.chars().filter(c -> c >= 0x0900 && c <= 0x097f).count() >= 10);
                assertTrue(cropped.chars().filter(c -> c >= 'A' && c <= 'Z' || c >= 'a' && c <= 'z').count() >= 10);
            } finally { Files.deleteIfExists(profile); }
        } finally { service.destroy(); }
    }
}
