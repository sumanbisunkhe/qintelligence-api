package com.qpixel.edi.service.impl;

import com.qpixel.edi.dto.DocumentLayout;
import org.junit.jupiter.api.Test;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class TableCellRecoveryTest {
    private BufferedImage image(boolean ink) {
        var image = new BufferedImage(600, 800, BufferedImage.TYPE_BYTE_GRAY);
        var g = image.createGraphics();
        g.setColor(Color.WHITE); g.fillRect(0, 0, 600, 800);
        if (ink) { g.setColor(Color.BLACK); g.fillRect(130, 230, 35, 15); }
        g.dispose(); return image;
    }
    private List<DocumentLayout.Table> tables() {
        return List.of(new DocumentLayout.Table("box", .2, .25, .2, .1,
                List.of(new DocumentLayout.Cell(0, 0, .2, .25, .2, .1, "", 0)), true));
    }
    private String tsv(int confidence) {
        return "5\t1\t1\t1\t1\t1\t18\t38\t35\t15\t" + confidence + "\tRecovered";
    }
    @Test void recoversMissedBoxAndMapsWordsToOriginalPage() throws Exception {
        var lines = TableCellRecovery.recover(image(true), tables(), List.of(), crop -> tsv(92));
        assertEquals(1, lines.size()); assertEquals("Recovered", lines.get(0).text());
        assertEquals(130.0 / 600, lines.get(0).x(), .00001);
        assertEquals(230.0 / 800, lines.get(0).y(), .00001);
        assertEquals("Recovered", TableGridDetector.populate(tables(), lines).get(0).cells().get(0).text());
    }
    @Test void leavesBlankBoxesBlankWithoutCallingOcr() throws Exception {
        var calls = new AtomicInteger();
        var result = TableCellRecovery.recover(image(false), tables(), List.of(), crop -> {
            calls.incrementAndGet(); return tsv(99);
        });
        assertTrue(result.isEmpty()); assertEquals(0, calls.get());
    }
    @Test void rejectsUncertainRecovery() throws Exception {
        assertTrue(TableCellRecovery.recover(image(true), tables(), List.of(), crop -> tsv(30)).isEmpty());
    }
    @Test void ordersWordsByRowDespiteDifferentGlyphHeights() {
        assertEquals("First Second\nNext", TableGridDetector.cellText(List.of(
                new DocumentLayout.Word("Second", .3, .2, .1, .03, .9),
                new DocumentLayout.Word("First", .1, .205, .1, .025, .9),
                new DocumentLayout.Word("Next", .1, .25, .1, .03, .9))));
    }
    @Test void detectsSmallSingleBox() {
        var image = image(false); var g = image.createGraphics(); g.setColor(Color.BLACK);
        g.drawRect(120, 200, 120, 80); g.dispose();
        assertEquals(1, TableGridDetector.detect(image, List.of()).size());
        assertEquals(1, TableGridDetector.detect(image, List.of()).get(0).cells().size());
    }
    @Test void preservesIsolatedTextStrokesWhenSuppressingBorders() {
        var image = image(false); var g = image.createGraphics(); g.setColor(Color.BLACK);
        g.drawLine(120, 200, 240, 200); g.dispose();
        var cleaned = TableGridDetector.withoutRules(image);
        assertEquals(image.getRGB(180, 200), cleaned.getRGB(180, 200));
    }
    @Test void preservesEmptyMiddleColumns() {
        var table = new DocumentLayout.Table("grid", .1, .2, .6, .1, List.of(
                new DocumentLayout.Cell(0, 0, .1, .2, .2, .1, "Label", .9),
                new DocumentLayout.Cell(0, 1, .3, .2, .2, .1, "", 0),
                new DocumentLayout.Cell(0, 2, .5, .2, .2, .1, "Value", .9)), true);
        var page = LayoutAnalyzer.analyze(new DocumentLayout.Page(1, 600, 800, "OCR", List.of(), List.of(), List.of(table), "source"));
        assertEquals("Label  |    |  Value", page.blocks().get(0).text());
    }

    @Test void skipsCompletelyEmptyArtifactRowsInTable() {
        var table = new DocumentLayout.Table("grid", .1, .2, .6, .3, List.of(
                new DocumentLayout.Cell(0, 0, .1, .20, .3, .05, "Header 1", .9),
                new DocumentLayout.Cell(0, 1, .4, .20, .3, .05, "Header 2", .9),
                // Empty artifact row between header and body
                new DocumentLayout.Cell(1, 0, .1, .25, .3, .01, "", 0),
                new DocumentLayout.Cell(1, 1, .4, .25, .3, .01, "", 0),
                new DocumentLayout.Cell(2, 0, .1, .26, .3, .05, "Row 1", .9),
                new DocumentLayout.Cell(2, 1, .4, .26, .3, .05, "100.00", .9)), true);
        var page = LayoutAnalyzer.analyze(new DocumentLayout.Page(1, 600, 800, "OCR", List.of(), List.of(), List.of(table), "source"));
        assertEquals("Header 1  |  Header 2\nRow 1  |  100.00", page.blocks().get(0).text());
    }

    @Test void deduplicatesThickAndDoubleStrokeRules() {
        var image = image(false);
        var g = image.createGraphics();
        g.setColor(Color.BLACK);
        // Draw thick/double outer box with 3px separation
        g.drawRect(100, 200, 200, 100);
        g.drawRect(103, 203, 194, 94);
        g.dispose();
        var tables = TableGridDetector.detect(image, List.of());
        assertEquals(1, tables.size());
        assertEquals(1, tables.get(0).cells().size());
    }
}
