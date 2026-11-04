package com.qpixel.edi.service.impl;

import com.qpixel.edi.dto.DocumentLayout;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Detect ruled grids from the actual page; unruled tables remain ordinary text blocks. */
final class TableGridDetector {
    record Rule(int start, int end, int position) {}
    static List<DocumentLayout.Table> detect(BufferedImage image, List<DocumentLayout.Line> lines) {
        int step = Math.max(1, image.getWidth() / 1200);
        int width = image.getWidth() / step, height = image.getHeight() / step;
        List<Rule> horizontal = rules(image, step, true, width, height, Math.max(40, width / 12));
        List<Rule> vertical = rules(image, step, false, height, width, Math.max(30, height / 60));
        if (horizontal.size() > 50 || vertical.size() > 50) return List.of();
        int[] parent = new int[horizontal.size() + vertical.size()];
        for (int i = 0; i < parent.length; i++) parent[i] = i;
        for (int h = 0; h < horizontal.size(); h++) for (int v = 0; v < vertical.size(); v++) {
            var a = horizontal.get(h); var b = vertical.get(v);
            if (b.position() >= a.start() - 5 && b.position() <= a.end() + 5
                    && a.position() >= b.start() - 5 && a.position() <= b.end() + 5)
                parent[root(parent, h)] = root(parent, horizontal.size() + v);
        }
        List<DocumentLayout.Table> tables = new ArrayList<>();
        for (int group = 0; group < parent.length; group++) {
            if (root(parent, group) != group) continue;
            List<Rule> hs = new ArrayList<>(), vs = new ArrayList<>();
            for (int i = 0; i < horizontal.size(); i++) if (root(parent, i) == group) hs.add(horizontal.get(i));
            for (int i = 0; i < vertical.size(); i++) if (root(parent, horizontal.size() + i) == group) vs.add(vertical.get(i));
            if (hs.size() < 2 || vs.size() < 2) continue;
            hs.sort(Comparator.comparingInt(Rule::position)); vs.sort(Comparator.comparingInt(Rule::position));
            int minSpacing = Math.max(6, Math.min(width, height) / 120);
            hs = deduplicate(hs, minSpacing);
            vs = deduplicate(vs, minSpacing);
            if (hs.size() < 2 || vs.size() < 2) continue;
            double left = vs.get(0).position() / (double) width, right = vs.get(vs.size() - 1).position() / (double) width;
            double top = hs.get(0).position() / (double) height, bottom = hs.get(hs.size() - 1).position() / (double) height;
            List<DocumentLayout.Cell> cells = new ArrayList<>();
            var words = lines.stream().flatMap(l -> l.words().stream()).toList();
            for (int row = 0; row < hs.size() - 1; row++) for (int column = 0; column < vs.size() - 1; column++) {
                double x = vs.get(column).position() / (double) width, y = hs.get(row).position() / (double) height;
                double w = (vs.get(column + 1).position() - vs.get(column).position()) / (double) width;
                double h = (hs.get(row + 1).position() - hs.get(row).position()) / (double) height;
                var inside = words.stream().filter(word -> word.x() + word.width() / 2 >= x
                        && word.x() + word.width() / 2 < x + w && word.y() + word.height() / 2 >= y
                        && word.y() + word.height() / 2 < y + h).sorted(Comparator.comparingDouble(DocumentLayout.Word::y)
                        .thenComparingDouble(DocumentLayout.Word::x)).toList();
                cells.add(new DocumentLayout.Cell(row, column, x, y, w, h,
                        cellText(inside),
                        inside.stream().mapToDouble(DocumentLayout.Word::confidence).average().orElse(0)));
            }
            // Candidate grids can have merged cells or handwriting: always expose review status.
            tables.add(new DocumentLayout.Table("table-" + (tables.size() + 1), left, top, right - left, bottom - top, cells, true));
        }
        return tables;
    }
    static List<DocumentLayout.Table> populate(List<DocumentLayout.Table> tables, List<DocumentLayout.Line> lines) {
        var words = lines.stream().flatMap(line -> line.words().stream()).toList();
        return tables.stream().map(table -> {
            var cells = table.cells().stream().map(cell -> {
                var inside = words.stream().filter(word -> word.x() + word.width() / 2 >= cell.x()
                        && word.x() + word.width() / 2 < cell.x() + cell.width()
                        && word.y() + word.height() / 2 >= cell.y()
                        && word.y() + word.height() / 2 < cell.y() + cell.height())
                        .sorted(Comparator.comparingDouble(DocumentLayout.Word::y).thenComparingDouble(DocumentLayout.Word::x)).toList();
                return new DocumentLayout.Cell(cell.row(), cell.column(), cell.x(), cell.y(), cell.width(), cell.height(),
                        cellText(inside),
                        inside.stream().mapToDouble(DocumentLayout.Word::confidence).average().orElse(0));
            }).toList();
            return new DocumentLayout.Table(table.id(), table.x(), table.y(), table.width(), table.height(), cells, table.needsReview());
        }).toList();
    }

    /** Group by overlapping text baselines before sorting left-to-right: glyph tops vary. */
    static String cellText(List<DocumentLayout.Word> words) {
        var rows = new ArrayList<List<DocumentLayout.Word>>();
        for (var word : words.stream().sorted(Comparator.comparingDouble(DocumentLayout.Word::y)).toList()) {
            List<DocumentLayout.Word> target = null;
            for (var row : rows) {
                var anchor = row.get(0);
                double overlap = Math.min(anchor.y() + anchor.height(), word.y() + word.height())
                        - Math.max(anchor.y(), word.y());
                if (overlap >= Math.min(anchor.height(), word.height()) * .45) { target = row; break; }
            }
            if (target == null) { target = new ArrayList<>(); rows.add(target); }
            target.add(word);
        }
        return rows.stream().map(row -> row.stream().sorted(Comparator.comparingDouble(DocumentLayout.Word::x))
                .map(DocumentLayout.Word::text).collect(java.util.stream.Collectors.joining(" ")))
                .collect(java.util.stream.Collectors.joining("\n"));
    }

    /** Remove long ruled table strokes before OCR while retaining the original image for cell geometry. */
    static BufferedImage withoutRules(BufferedImage image) {
        int step = Math.max(1, image.getWidth() / 1200);
        int width = image.getWidth() / step, height = image.getHeight() / step;
        List<Rule> horizontal = rules(image, step, true, width, height, Math.max(40, width / 12));
        List<Rule> vertical = rules(image, step, false, height, width, Math.max(30, height / 60));
        if (horizontal.isEmpty() && vertical.isEmpty()) return image;
        BufferedImage cleaned = new BufferedImage(image.getWidth(), image.getHeight(), BufferedImage.TYPE_BYTE_GRAY);
        var graphics = cleaned.createGraphics();
        try {
            graphics.drawImage(image, 0, 0, null);
            graphics.setColor(java.awt.Color.WHITE);
            int thickness = Math.max(2, step * 3);
            // Short strokes can be Devanagari headlines or character stems. Erase
            // only rules supported by two perpendicular borders, never isolated text.
            for (Rule rule : horizontal) if (vertical.stream().filter(v -> intersects(rule, v)).count() >= 2)
                graphics.fillRect(rule.start() * step, rule.position() * step - thickness / 2,
                        (rule.end() - rule.start() + 1) * step, thickness);
            for (Rule rule : vertical) if (horizontal.stream().filter(h -> intersects(h, rule)).count() >= 2)
                graphics.fillRect(rule.position() * step - thickness / 2, rule.start() * step,
                        thickness, (rule.end() - rule.start() + 1) * step);
        } finally { graphics.dispose(); }
        return cleaned;
    }

    private static boolean intersects(Rule horizontal, Rule vertical) {
        return vertical.position() >= horizontal.start() - 5 && vertical.position() <= horizontal.end() + 5
                && horizontal.position() >= vertical.start() - 5 && horizontal.position() <= vertical.end() + 5;
    }

    private static List<Rule> deduplicate(List<Rule> rules, int minSpacing) {
        if (rules.size() < 2) return rules;
        List<Rule> result = new ArrayList<>();
        Rule current = rules.get(0);
        for (int i = 1; i < rules.size(); i++) {
            Rule next = rules.get(i);
            if (next.position() - current.position() <= minSpacing) {
                current = new Rule(Math.min(current.start(), next.start()),
                        Math.max(current.end(), next.end()), (current.position() + next.position()) / 2);
            } else {
                result.add(current);
                current = next;
            }
        }
        result.add(current);
        return result;
    }

    private static int root(int[] parents, int i) { while (parents[i] != i) i = parents[i]; return i; }
    private static List<Rule> rules(BufferedImage image, int step, boolean horizontal, int length, int count, int minimum) {
        List<Rule> result = new ArrayList<>();
        for (int position = 0; position < count; position++) {
            int start = -1, lastInk = -1, ink = 0;
            for (int i = 0; i <= length; i++) {
                boolean dark = i < length && image.getRaster().getSample(horizontal ? i * step : position * step,
                        horizontal ? position * step : i * step, 0) < 140;
                if (dark) { if (start < 0) start = i; lastInk = i; ink++; }
                if (start >= 0 && (!dark && i - lastInk > 3 || i == length)) {
                    if (lastInk - start >= minimum && ink >= (lastInk - start) * .8) {
                        Rule rule = new Rule(start, lastInk, position);
                        if (!result.isEmpty()) {
                            Rule previous = result.get(result.size() - 1);
                            if (position - previous.position() <= 5 && Math.abs(start - previous.start()) < 15
                                    && Math.abs(lastInk - previous.end()) < 15) {
                                result.set(result.size() - 1, new Rule(Math.min(start, previous.start()),
                                        Math.max(lastInk, previous.end()), position));
                            } else result.add(rule);
                        } else result.add(rule);
                    }
                    start = -1; ink = 0;
                }
            }
        }
        return result;
    }
}
