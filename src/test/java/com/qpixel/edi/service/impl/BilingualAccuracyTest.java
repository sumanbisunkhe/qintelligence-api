package com.qpixel.edi.service.impl;

import com.qpixel.edi.entity.DocumentType;
import org.junit.jupiter.api.Test;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class BilingualAccuracyTest {
    @Test
    void parsesNepaliLabelsAndDigitsWithoutRewritingOriginal() {
        String raw = """
                स्वास्थ्य बीमा दाबी फारम
                बीमितको नाम: सीता शर्मा
                पोलिसी नम्बर: NP-१२३४
                मिति: २०८२-०६-२१
                सदस्यको नाम: सीता शर्मा
                उमेर: ३२
                अस्पतालको नाम: वीर अस्पताल
                निदान: ज्वरो
                कोठा शुल्क: १,५००.५०
                नर्सिङ शुल्क: ५००
                कुल दाबी रकम: २,०००.५०
                """;
        assertEquals(DocumentType.MISCELLANEOUS, DocumentTypeExtractor.extract(raw));
        var result = QuickExtractionServiceImpl.buildClaimFormData(raw, UUID.randomUUID(), "MISCELLANEOUS");
        assertEquals(raw, result.getFields().get("rawText").getValue());
        assertEquals("QUICK_EXTRACTED", result.getStatus());
    }

    @Test
    void normalizationPreservesNepaliNamesContainingLabelWords() {
        assertEquals("Member's Name: मिति शर्मा\nAge: 21", BilingualText.forParsing("सदस्यको नाम: मिति शर्मा\nउमेर: २१"));
    }

    @Test
    void blankPageIsNotRotatedAndTransparentImageHasWhiteBackground() {
        BufferedImage blank = new BufferedImage(700, 900, BufferedImage.TYPE_BYTE_GRAY);
        Graphics2D graphics = blank.createGraphics();
        graphics.setColor(Color.WHITE); graphics.fillRect(0, 0, 700, 900); graphics.dispose();
        assertEquals(0, OcrImagePreprocessor.correctionAngle(blank));
        assertSame(blank, OcrImagePreprocessor.clean(blank, true, true));
        BufferedImage transparent = new BufferedImage(2000, 100, BufferedImage.TYPE_INT_ARGB);
        assertEquals(255, QuickExtractionServiceImpl.prepareForOcr(transparent).getRaster().getSample(0, 0, 0));
    }

    @Test
    void deskewRecoversTiltedLinesWithoutClipping() {
        BufferedImage page = new BufferedImage(700, 900, BufferedImage.TYPE_BYTE_GRAY);
        Graphics2D graphics = page.createGraphics();
        graphics.setColor(Color.WHITE); graphics.fillRect(0, 0, 700, 900);
        graphics.setColor(Color.BLACK);
        for (int y = 100; y < 800; y += 50) graphics.fillRect(80, y, 500, 3);
        graphics.dispose();
        BufferedImage tilted = OcrImagePreprocessor.rotate(page, 3);
        double angle = OcrImagePreprocessor.correctionAngle(tilted);
        assertEquals(-3, angle, 0.5);
        BufferedImage corrected = OcrImagePreprocessor.clean(tilted, true, false);
        assertTrue(corrected.getWidth() >= tilted.getWidth());
    }

    @Test
    void regionProfileDeserializesAndRetainsOrderedCoordinates() {
        OcrRegion[] regions = new tools.jackson.databind.ObjectMapper().readValue(
                "[{\"page\":1,\"name\":\"memberName\",\"x\":0.1,\"y\":0.2,\"width\":0.8,\"height\":0.1,\"psm\":7}]",
                OcrRegion[].class);
        assertEquals("memberName", regions[0].name());
        assertEquals(7, regions[0].psm());
    }

    @Test
    void rejectsRegionOutsidePageAndInvalidSegmentation() {
        assertThrows(IllegalArgumentException.class, () -> new OcrRegion(1, "name", .9, 0, .2, .2, 7));
        assertThrows(IllegalArgumentException.class, () -> new OcrRegion(1, "name", 0, 0, .2, .2, 0));
        assertThrows(IllegalArgumentException.class, () -> new OcrRegion(1, "name", Double.NaN, 0, .2, .2, 7));
    }
}
