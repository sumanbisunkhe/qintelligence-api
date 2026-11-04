package com.qpixel.edi.service.impl;

import com.qpixel.edi.dto.DocumentLayout;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

/** Layout is independent of document type, field templates, and page sequence. */
final class LayoutAnalyzer {
    static DocumentLayout.Page analyze(DocumentLayout.Page page) {
        List<DocumentLayout.Block> blocks = new ArrayList<>();
        var groups = new LinkedHashMap<String, List<Integer>>();
        var order = ReadingOrderResolver.order(page.lines());
        DocumentLayout.Line previous = null;
        String paragraph = "";
        int paragraphIndex = 0;
        for (int i : order) {
            var line = page.lines().get(i);
            boolean inTable = page.tables() != null && page.tables().stream().anyMatch(t -> overlaps(line, t));
            if (inTable) continue;
            if (line.blockId() == null || line.blockId().isBlank()) {
                boolean continuation = previous != null && Math.abs(line.x() - previous.x()) < .025
                        && line.y() >= previous.y() && line.y() - previous.y() < Math.max(line.height(), previous.height()) * 2.2
                        && Math.max(line.height(), previous.height()) < Math.min(line.height(), previous.height()) * 1.8;
                if (!continuation) paragraph = "paragraph-" + (++paragraphIndex);
            }
            String group = line.blockId() == null || line.blockId().isBlank() ? paragraph : "block-" + line.blockId();
            previous = line;
            groups.computeIfAbsent(group, ignored -> new ArrayList<>()).add(i);
        }
        for (var entry : groups.entrySet()) {
            var lines = entry.getValue().stream().map(page.lines()::get).toList();
            double x = lines.stream().mapToDouble(DocumentLayout.Line::x).min().orElse(0);
            double y = lines.stream().mapToDouble(DocumentLayout.Line::y).min().orElse(0);
            double right = lines.stream().mapToDouble(l -> l.x() + l.width()).max().orElse(x);
            double bottom = lines.stream().mapToDouble(l -> l.y() + l.height()).max().orElse(y);
            double confidence = lines.stream().mapToDouble(DocumentLayout.Line::confidence).average().orElse(0);
            blocks.add(new DocumentLayout.Block(entry.getKey(), "text", x, y, right - x, bottom - y, 0,
                    lines.stream().map(DocumentLayout.Line::text).collect(java.util.stream.Collectors.joining("\n")),
                    confidence, confidence < .65 || lines.stream().anyMatch(l -> l.words() != null
                            && l.words().stream().anyMatch(w -> w.confidence() < .5)), entry.getValue()));
        }
        if (page.tables() != null) for (var table : page.tables()) {
            StringBuilder text = new StringBuilder();
            var rows = new java.util.TreeMap<Integer, List<DocumentLayout.Cell>>();
            for (var cell : table.cells()) rows.computeIfAbsent(cell.row(), ignored -> new ArrayList<>()).add(cell);
            for (var row : rows.values()) {
                boolean hasText = row.stream().anyMatch(cell -> cell.text() != null && !cell.text().isBlank());
                if (!hasText) continue;
                if (text.length() > 0) text.append('\n');
                text.append(row.stream().sorted(java.util.Comparator.comparingInt(DocumentLayout.Cell::column))
                        .map(cell -> cell.text() == null ? "" : cell.text().strip().replace("\n", " / "))
                        .collect(java.util.stream.Collectors.joining("  |  ")));
            }
            if (table.cells().stream().anyMatch(cell -> cell.text() != null && !cell.text().isBlank())) {
                blocks.add(new DocumentLayout.Block(table.id(), "table", table.x(), table.y(), table.width(), table.height(),
                        0, text.toString(), table.cells().stream().filter(c -> !c.text().isBlank())
                        .mapToDouble(DocumentLayout.Cell::confidence).average().orElse(0), true, List.of()));
            }
        }
        var bounds = blocks.stream().map(b -> new DocumentLayout.Line(b.text(), b.x(), b.y(), b.width(), b.height(), b.confidence())).toList();
        List<DocumentLayout.Block> sorted = new ArrayList<>();
        for (int i : ReadingOrderResolver.order(bounds)) {
            var b = blocks.get(i);
            sorted.add(new DocumentLayout.Block(b.id(), b.type(), b.x(), b.y(), b.width(), b.height(), sorted.size(),
                    b.text(), b.confidence(), b.needsReview(), b.lineIndices()));
        }
        return new DocumentLayout.Page(page.page(), page.width(), page.height(), page.source(), page.lines(),
                sorted, page.tables() == null ? List.of() : page.tables(), "recursive-whitespace-cuts");
    }
    private static boolean overlaps(DocumentLayout.Line line, DocumentLayout.Table table) {
        // Remove a line from the narrative only when all its words belong inside a grid.
        if (line.words() == null || line.words().isEmpty()) return false;
        return line.words().stream().allMatch(w -> w.x() + w.width() / 2 >= table.x()
                && w.x() + w.width() / 2 <= table.x() + table.width()
                && w.y() + w.height() / 2 >= table.y() && w.y() + w.height() / 2 <= table.y() + table.height());
    }
}
