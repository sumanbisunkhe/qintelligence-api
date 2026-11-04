package com.qpixel.edi.service.impl;

import com.qpixel.edi.dto.DocumentLayout;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Recursive whitespace cuts adapt to columns, full-width headings and separated document panels. */
final class ReadingOrderResolver {
    static List<Integer> order(List<DocumentLayout.Line> lines) {
        List<Integer> indices = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) indices.add(i);
        return cut(lines, indices, 0);
    }
    private static List<Integer> cut(List<DocumentLayout.Line> lines, List<Integer> ids, int depth) {
        if (ids.size() < 2 || depth > 30) return ids;
        double height = ids.stream().mapToDouble(i -> lines.get(i).height()).sorted().skip(ids.size() / 2).findFirst().orElse(.02);
        double vertical = gap(lines, ids, true, Math.max(.025, height * 1.3));
        double horizontal = gap(lines, ids, false, Math.max(.012, height * .9));
        boolean x = vertical >= 0;
        double split = x ? vertical : horizontal;
        if (split < 0) return ids.stream().sorted(Comparator.<Integer>comparingDouble(i -> lines.get(i).y())
                .thenComparingDouble(i -> lines.get(i).x())).toList();
        List<Integer> first = new ArrayList<>(), second = new ArrayList<>();
        for (int i : ids) {
            var line = lines.get(i);
            ((x ? line.x() : line.y()) < split ? first : second).add(i);
        }
        if (first.isEmpty() || second.isEmpty()) return ids;
        List<Integer> result = new ArrayList<>(cut(lines, first, depth + 1));
        result.addAll(cut(lines, second, depth + 1));
        return result;
    }
    private static double gap(List<DocumentLayout.Line> lines, List<Integer> ids, boolean x, double minimum) {
        var sorted = ids.stream().sorted(Comparator.comparingDouble(i -> x ? lines.get(i).x() : lines.get(i).y())).toList();
        double end = -1, bestGap = minimum, split = -1;
        for (int i : sorted) {
            var line = lines.get(i);
            double start = x ? line.x() : line.y();
            if (end >= 0 && start - end > bestGap) { bestGap = start - end; split = (start + end) / 2; }
            end = Math.max(end, start + (x ? line.width() : line.height()));
        }
        return split;
    }
}
