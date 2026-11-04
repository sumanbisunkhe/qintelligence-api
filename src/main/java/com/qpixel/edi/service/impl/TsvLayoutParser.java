package com.qpixel.edi.service.impl;

import com.qpixel.edi.dto.DocumentLayout;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

final class TsvLayoutParser {
    static List<DocumentLayout.Line> parse(String tsv, double width, double height) {
        var groups = new LinkedHashMap<String, List<DocumentLayout.Word>>();
        for (String row : tsv.split("\\R")) {
            String[] values = row.split("\\t", 12);
            if (values.length != 12 || !"5".equals(values[0]) || values[11].isBlank()) continue;
            try {
                double x = Double.parseDouble(values[6]) / width, y = Double.parseDouble(values[7]) / height;
                double w = Double.parseDouble(values[8]) / width, h = Double.parseDouble(values[9]) / height;
                double confidence = Double.parseDouble(values[10]) / 100;
                if (!Double.isFinite(x + y + w + h + confidence) || w <= 0 || h <= 0) continue;
                String key = values[2] + ":" + values[3] + ":" + values[4];
                groups.computeIfAbsent(key, ignored -> new ArrayList<>()).add(new DocumentLayout.Word(
                        values[11], x, y, w, h, Math.max(0, Math.min(1, confidence))));
            } catch (NumberFormatException ignored) { /* Header/malformed row, never fabricate coordinates. */ }
        }
        List<DocumentLayout.Line> lines = new ArrayList<>();
        for (var entry : groups.entrySet()) {
            var words = entry.getValue();
            double x = words.stream().mapToDouble(DocumentLayout.Word::x).min().orElse(0);
            double y = words.stream().mapToDouble(DocumentLayout.Word::y).min().orElse(0);
            double right = words.stream().mapToDouble(w -> w.x() + w.width()).max().orElse(x);
            double bottom = words.stream().mapToDouble(w -> w.y() + w.height()).max().orElse(y);
            int count = words.stream().mapToInt(w -> w.text().codePointCount(0, w.text().length())).sum();
            double confidence = words.stream().mapToDouble(w -> w.confidence() * w.text().codePointCount(0, w.text().length())).sum() / Math.max(1, count);
            lines.add(new DocumentLayout.Line(words.stream().map(DocumentLayout.Word::text)
                    .collect(java.util.stream.Collectors.joining(" ")), x, y, right - x, bottom - y,
                    confidence, entry.getKey().split(":")[0], List.copyOf(words)));
        }
        return lines;
    }
}
