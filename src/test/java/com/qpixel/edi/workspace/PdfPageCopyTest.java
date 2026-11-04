package com.qpixel.edi.workspace;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import org.apache.pdfbox.io.MemoryUsageSetting;
import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.interactive.annotation.*;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PdfPageCopyTest {
    @Test void appearanceStreamsSurviveSourceClosure() throws Exception {
        byte[] fixture;
        try (var original = new PDDocument()) {
            var page = new PDPage(); original.addPage(page);
            var annotation = new PDAnnotationSquareCircle(PDAnnotationSquareCircle.SUB_TYPE_SQUARE);
            annotation.setRectangle(new PDRectangle(10, 10, 100, 100));
            var appearance = new PDAppearanceStream(original);
            appearance.setBBox(new PDRectangle(100, 100));
            appearance.setResources(new PDResources());
            try (var stream = appearance.getCOSObject().createOutputStream()) {
                stream.write("1 0 0 rg 0 0 100 100 re f".getBytes(StandardCharsets.US_ASCII));
            }
            var appearances = new PDAppearanceDictionary(); appearances.setNormalAppearance(appearance);
            annotation.setAppearance(appearances); page.getAnnotations().add(annotation);
            var bytes = new ByteArrayOutputStream(); original.save(bytes); fixture = bytes.toByteArray();
        }
        try (var destination = new PDDocument(MemoryUsageSetting.setupTempFileOnly())) {
            try (var source = PDDocument.load(new java.io.ByteArrayInputStream(fixture), MemoryUsageSetting.setupTempFileOnly())) {
                PdfPageCopy.append(destination, source.getPage(0));
            }
            var saved = new ByteArrayOutputStream(); destination.save(saved);
            try (var reopened = PDDocument.load(saved.toByteArray())) {
                assertEquals(1, reopened.getNumberOfPages());
                assertEquals(1, reopened.getPage(0).getAnnotations().size());
                var image = new PDFRenderer(reopened).renderImage(0);
                assertEquals(0xff0000, image.getRGB(50, image.getHeight()-50) & 0xffffff);
            }
        }
    }
}
