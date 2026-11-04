package com.qpixel.edi.service.impl;

import com.qpixel.edi.dto.DocumentLayout;
import java.util.Comparator;

final class LayoutTextFormatter {
    static String format(DocumentLayout layout) {
        StringBuilder text = new StringBuilder();
        for (var page : layout.pages()) {
            if (text.length() > 0) text.append("\n\n[PAGE_BREAK]\n\n");
            // Respect inferred block reading order; a global Y sort interleaves separate columns.
            if (page.blocks() != null && !page.blocks().isEmpty()) {
                for (var block : page.blocks()) {
                    if (text.length() > 0 && text.charAt(text.length() - 1) != '\n') text.append('\n');
                    int indent = Math.max(0, Math.min(80, (int) Math.round(block.x() * 100)));
                    text.append(" ".repeat(indent));
                    text.append(block.text().replace("\n", "\n" + " ".repeat(indent))).append("\n\n");
                }
                continue;
            }
            var lines = page.lines().stream().sorted(Comparator.comparingDouble(DocumentLayout.Line::y)
                    .thenComparingDouble(DocumentLayout.Line::x)).toList();
            double characterWidth = lines.stream().filter(l -> !l.text().isBlank() && l.width() > 0)
                    .mapToDouble(l -> l.width() / l.text().codePointCount(0, l.text().length())).sorted()
                    .skip(Math.max(0, lines.size() / 2 - 1)).findFirst().orElse(1.0 / 100);
            characterWidth = Math.max(1.0 / 250, Math.min(1.0 / 40, characterWidth));
            double previousY = -1;
            double lineHeight = lines.stream().mapToDouble(DocumentLayout.Line::height).filter(h -> h > 0)
                    .average().orElse(.02);
            int column = 0;
            for (var line : lines) {
                if (previousY >= 0 && Math.abs(line.y() - previousY) > lineHeight * .5) {
                    int breaks = Math.max(1, Math.min(6, (int) Math.round((line.y() - previousY) / (lineHeight * 1.4))));
                    text.append("\n".repeat(breaks)); column = 0;
                }
                int target = Math.max(0, Math.min(250, (int) Math.round(line.x() / characterWidth)));
                text.append(" ".repeat(Math.max(column == 0 ? 0 : 1, target - column)));
                String value = line.text().replaceAll("[\\r\\n]+$", "");
                text.append(value);
                column = Math.max(column, target) + value.codePointCount(0, value.length());
                previousY = line.y();
            }
        }
        return text.toString();
    }
}
