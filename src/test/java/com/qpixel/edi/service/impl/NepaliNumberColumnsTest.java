package com.qpixel.edi.service.impl;

import com.qpixel.edi.dto.DocumentLayout;
import java.awt.image.BufferedImage;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class NepaliNumberColumnsTest {
    private final BufferedImage image = new BufferedImage(1000, 1000, BufferedImage.TYPE_BYTE_GRAY);
    private final DocumentLayout.Line column = new DocumentLayout.Line("SY IG a pe", .18, .15, .02, .10, .44);

    @Test void mapsRecognizedNumbersToOriginalPageAndPreservesUncertainty() throws Exception {
        var result = NepaliNumberColumns.recover(image, List.of(column), column.text(), crop ->
                row(41, 38, "५.", 29) + row(41, 78, "६.", 51) + row(41, 128, "९.", 40));
        assertEquals(List.of("५.", "६.", "९."), result.lines().stream().map(DocumentLayout.Line::text).toList());
        assertEquals(.18, result.lines().get(0).x(), .002);
        assertEquals(.15, result.lines().get(0).y(), .002);
        assertEquals(.29, result.lines().get(0).confidence(), .001);
        assertEquals("५.\n६.\n९.", result.text());
    }

    @Test void retainsOriginalWhenNoReliableColumnWasFound() throws Exception {
        var result = NepaliNumberColumns.recover(image, List.of(column), column.text(), crop -> row(41, 38, "५.", 29));
        assertEquals(List.of(column), result.lines());
        assertEquals(column.text(), result.text());
    }

    @Test void excludesParagraphNumbersAndDoesNotRerunOrdinaryLines() throws Exception {
        var result = NepaliNumberColumns.recover(image, List.of(column), column.text(), crop ->
                row(200, 38, "२०८१", 90) + row(41, 38, "र", 80));
        assertEquals(List.of(column), result.lines());
        var ordinary = new DocumentLayout.Line("६ महिना", .20, .15, .20, .02, .8);
        var untouched = NepaliNumberColumns.recover(image, List.of(ordinary), ordinary.text(), crop -> { fail("Unexpected recovery"); return ""; });
        assertEquals(List.of(ordinary), untouched.lines());
    }

    private String row(int x, int y, String text, int confidence) {
        return "5\t1\t1\t1\t1\t1\t" + x + "\t" + y + "\t10\t12\t" + confidence + "\t" + text + "\n";
    }
}
