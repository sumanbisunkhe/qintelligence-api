package com.qpixel.edi.service.impl;

import com.qpixel.edi.dto.ClaimFormData;
import com.qpixel.edi.dto.FieldData;
import org.junit.jupiter.api.Test;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.springframework.mock.web.MockMultipartFile;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.qpixel.edi.entity.DocumentType;

class QuickExtractionServiceImplTest {

    @Test
    void quickExtractEmitsGenericExtractionWithoutTemplateFields() throws Exception {
        QuickExtractionServiceImpl service = new QuickExtractionServiceImpl("", "eng", 200, 10);
        try {
            ClaimFormData scanned = service.quickExtract(pdf("scan.pdf", "MEDICAL CLAIM FORM"),
                    UUID.randomUUID(), DocumentType.MISCELLANEOUS);
            assertEquals("MISCELLANEOUS", scanned.getDocumentType());
            assertFalse(scanned.getFields().containsKey("template"));

            ClaimFormData invoice = service.quickExtract(pdf("invoice-scan.pdf", "INVOICE FOR OFFICE SUPPLIES"),
                    UUID.randomUUID(), DocumentType.MISCELLANEOUS);
            assertEquals("MISCELLANEOUS", invoice.getDocumentType());
            assertFalse(invoice.getFields().containsKey("template"));
        } finally {
            service.destroy();
        }
    }

    private static MockMultipartFile pdf(String filename, String title) throws Exception {
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            PDPage page = new PDPage();
            document.addPage(page);
            try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                content.beginText();
                content.setFont(PDType1Font.HELVETICA, 12);
                content.newLineAtOffset(40, 750);
                content.showText(title);
                content.endText();
            }
            document.save(bytes);
            return new MockMultipartFile("file", filename, "application/pdf", bytes.toByteArray());
        }
    }

    @Test
    void buildClaimFormDataShouldPopulateStatusProcessedAtAndTextFields() {
        UUID documentId = UUID.fromString("11111111-1111-1111-1111-111111111111");

        ClaimFormData result = QuickExtractionServiceImpl.buildClaimFormData(
                "  First line\n\nSecond line  ",
                documentId,
                "CLAIM_FORM"
        );

        assertEquals("QUICK_EXTRACTED", result.getStatus());
        assertNotNull(result.getProcessedAt());

        FieldData rawTextField = result.getFields().get("rawText");
        FieldData processedTextField = result.getFields().get("processedText");

        assertEquals("  First line\n\nSecond line  ", rawTextField.getValue());
        assertEquals("  First line\n\nSecond line  ", processedTextField.getValue());
    }

    @Test
    void pageLooksScannedDetectsFullPageImage() throws Exception {
        try (PDDocument document = new PDDocument()) {
            PDPage page = new PDPage(PDRectangle.A4);
            document.addPage(page);
            BufferedImage scan = new BufferedImage(1700, 2200, BufferedImage.TYPE_BYTE_GRAY);
            PDImageXObject image = LosslessFactory.createFromImage(document, scan);
            try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                content.drawImage(image, 0, 0,
                        page.getMediaBox().getWidth(), page.getMediaBox().getHeight());
            }
            assertTrue(QuickExtractionServiceImpl.pageLooksScanned(page));
        }
    }

    @Test
    void pageLooksScannedIgnoresDigitalPages() throws Exception {
        try (PDDocument document = new PDDocument()) {
            PDPage textOnly = new PDPage(PDRectangle.A4);
            document.addPage(textOnly);
            try (PDPageContentStream content = new PDPageContentStream(document, textOnly)) {
                content.beginText();
                content.setFont(PDType1Font.HELVETICA, 12);
                content.newLineAtOffset(40, 750);
                content.showText("Digital text page with a real text layer");
                content.endText();
            }
            assertFalse(QuickExtractionServiceImpl.pageLooksScanned(textOnly));

            PDPage withLogo = new PDPage(PDRectangle.A4);
            document.addPage(withLogo);
            BufferedImage logo = new BufferedImage(100, 50, BufferedImage.TYPE_BYTE_GRAY);
            PDImageXObject logoImage = LosslessFactory.createFromImage(document, logo);
            try (PDPageContentStream content = new PDPageContentStream(document, withLogo)) {
                content.beginText();
                content.setFont(PDType1Font.HELVETICA, 12);
                content.newLineAtOffset(40, 750);
                content.showText("Digital page with a small embedded logo");
                content.endText();
                content.drawImage(logoImage, 40, 700, 100, 50);
            }
            assertFalse(QuickExtractionServiceImpl.pageLooksScanned(withLogo));
        }
    }

    @Test
    void prepareForOcrUpscalesSmallImagesToMinimumWidth() {
        BufferedImage small = new BufferedImage(500, 700, BufferedImage.TYPE_3BYTE_BGR);
        BufferedImage prepared = QuickExtractionServiceImpl.prepareForOcr(small);
        assertEquals(2000, prepared.getWidth());
        assertEquals(2800, prepared.getHeight());
        assertEquals(BufferedImage.TYPE_BYTE_GRAY, prepared.getType());

        BufferedImage large = new BufferedImage(2500, 3000, BufferedImage.TYPE_BYTE_GRAY);
        assertSame(large, QuickExtractionServiceImpl.prepareForOcr(large));
    }
}
