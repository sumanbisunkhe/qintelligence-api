package com.qpixel.edi.service.impl;

import com.qpixel.edi.dto.DocumentLayout;
import org.junit.jupiter.api.Test;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class DynamicLayoutTest {
    @Test
    void nativeHierarchyKeepsUncertainWordsAndTightBoxes() {
        String tsv = """
                level\tpage_num\tblock_num\tpar_num\tline_num\tword_num\tleft\ttop\twidth\theight\tconf\ttext
                5\t1\t2\t1\t1\t1\t10\t20\t40\t15\t92\tनेपाल
                5\t1\t2\t1\t1\t2\t60\t20\t5\t10\t0\t~
                5\t1\t3\t1\t1\t1\t150\t20\t40\t15\t90\tEnglish
                5\t1\t3\t1\t2\t1\tNaN\t20\t40\t15\t90\tbroken
                """;
        var lines = TsvLayoutParser.parse(tsv, 200, 100);
        assertEquals(2, lines.size());
        assertEquals("2", lines.get(0).blockId());
        assertEquals(2, lines.get(0).words().size());
        assertEquals(0, lines.get(0).words().get(1).confidence());
        assertEquals(.15, lines.get(0).height(), .0001);
    }

    @Test
    void shuffledTwoColumnPageReadsHeadingThenEachColumnThenFooter() {
        var lines = List.of(line("Right two", .60, .30, .30, .02), line("Left two", .05, .30, .30, .02),
                line("Heading", .05, .05, .85, .04), line("Right one", .60, .25, .30, .02),
                line("Footer", .05, .9, .85, .02), line("Left one", .05, .25, .30, .02));
        var text = ReadingOrderResolver.order(lines).stream().map(i -> lines.get(i).text()).toList();
        assertEquals(List.of("Heading", "Left one", "Left two", "Right one", "Right two", "Footer"), text);
    }

    @Test
    void detectsActualRuledGridWithoutClaimTemplate() {
        var image = new BufferedImage(600, 800, BufferedImage.TYPE_BYTE_GRAY);
        var g = image.createGraphics(); g.setColor(Color.WHITE); g.fillRect(0, 0, 600, 800); g.setColor(Color.BLACK);
        for (int x : new int[]{100, 300, 500}) g.drawLine(x, 200, x, 400);
        for (int y : new int[]{200, 300, 400}) g.drawLine(100, y, 500, y);
        g.dispose();
        var word = new DocumentLayout.Word("Amount", .2, .3, .1, .02, .9);
        var line = new DocumentLayout.Line("Amount", .2, .3, .1, .02, .9, "1", List.of(word));
        var tables = TableGridDetector.detect(image, List.of(line));
        assertEquals(1, tables.size()); assertEquals(4, tables.get(0).cells().size());
        assertEquals("Amount", tables.get(0).cells().get(0).text());
        assertTrue(tables.get(0).needsReview());
        var analyzed = LayoutAnalyzer.analyze(new DocumentLayout.Page(1, 600, 800, "OCR", List.of(line), List.of(), tables, "source"));
        assertEquals(1, analyzed.blocks().size()); assertEquals("table", analyzed.blocks().get(0).type());
    }

    @Test
    void changesInPageSequenceDoNotChangeLayoutOfIndividualPages() {
        var first = new DocumentLayout.Page(1, 600, 800, "OCR", List.of(line("Invoice", .1, .2, .6, .02)));
        var reordered = new DocumentLayout.Page(37, 600, 800, "OCR", first.lines());
        assertEquals(LayoutAnalyzer.analyze(first).blocks(), LayoutAnalyzer.analyze(reordered).blocks());
    }

    private static DocumentLayout.Line line(String text, double x, double y, double width, double height) {
        return new DocumentLayout.Line(text, x, y, width, height, 1);
    }
}
