package com.qpixel.edi.dto;

import java.util.List;

/** Normalized coordinates refer to the unmodified original page, with a top-left origin. */
public record DocumentLayout(String coordinateSystem, List<Page> pages) {
    public record Page(int page, double width, double height, String source, List<Line> lines,
                       List<Block> blocks, List<Table> tables, String readingOrderMethod, PageCategory category) {
        public Page(int page, double width, double height, String source, List<Line> lines,
                    List<Block> blocks, List<Table> tables, String readingOrderMethod) {
            this(page, width, height, source, lines, blocks, tables, readingOrderMethod, null);
        }
        public Page(int page, double width, double height, String source, List<Line> lines) {
            this(page, width, height, source, lines, List.of(), List.of(), "source");
        }
    }
    public record PageCategory(String code, String label, double confidence, String heading, boolean needsReview) {}
    public record Line(String text, double x, double y, double width, double height, double confidence,
                       String blockId, List<Word> words) {
        public Line(String text, double x, double y, double width, double height, double confidence) {
            this(text, x, y, width, height, confidence, "", List.of());
        }
    }
    public record Word(String text, double x, double y, double width, double height, double confidence) {}
    public record Block(String id, String type, double x, double y, double width, double height,
                        int readingOrder, String text, double confidence, boolean needsReview,
                        List<Integer> lineIndices) {}
    public record Table(String id, double x, double y, double width, double height,
                        List<Cell> cells, boolean needsReview) {}
    public record Cell(int row, int column, double x, double y, double width, double height,
                       String text, double confidence) {}
}
