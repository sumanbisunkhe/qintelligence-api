package com.qpixel.edi.service.impl;

import com.qpixel.edi.dto.DocumentLayout;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Recover list markers that page segmentation collapsed into a vertical word. */
final class NepaliNumberColumns {
    interface Recognizer { String tsv(BufferedImage image) throws IOException; }
    record Result(List<DocumentLayout.Line> lines, String text) {}

    static Result recover(BufferedImage image, List<DocumentLayout.Line> lines, String text,
                          Recognizer recognizer) throws IOException {
        var output = new ArrayList<DocumentLayout.Line>();
        int attempts = 0;
        for (var line : lines) {
            if (attempts >= 4 || line.confidence() >= .65 || line.x() > .35
                    || line.width() > .04 || line.height() < .035
                    || line.height() < line.width() * 2) {
                output.add(line); continue;
            }
            attempts++;
            int left = Math.max(0, (int)((line.x() - .016) * image.getWidth()));
            int top = Math.max(0, (int)((line.y() - .013) * image.getHeight()));
            int right = Math.max(left + 1, (int)(.96 * image.getWidth()));
            int bottom = Math.min(image.getHeight(), (int)((line.y() + line.height() + .024) * image.getHeight()));
            int padding = 25;
            var crop = new BufferedImage(right - left + padding * 2, bottom - top + padding * 2, BufferedImage.TYPE_BYTE_GRAY);
            var graphics = crop.createGraphics();
            try {
                graphics.setColor(Color.WHITE); graphics.fillRect(0, 0, crop.getWidth(), crop.getHeight());
                graphics.drawImage(image, padding, padding, crop.getWidth() - padding, crop.getHeight() - padding,
                        left, top, right, bottom, null);
            } finally { graphics.dispose(); }
            var recovered = new ArrayList<DocumentLayout.Line>();
            for (var candidate : TsvLayoutParser.parse(recognizer.tsv(crop), crop.getWidth(), crop.getHeight())) {
                for (var word : candidate.words()) {
                    if (!word.text().matches("[०-९]+[.,:।]*")) continue;
                    double x = (word.x() * crop.getWidth() + left - padding) / image.getWidth();
                    double y = (word.y() * crop.getHeight() + top - padding) / image.getHeight();
                    double width = word.width() * crop.getWidth() / image.getWidth();
                    double height = word.height() * crop.getHeight() / image.getHeight();
                    if (x < line.x() - .012 || x > line.x() + line.width() + .012
                            || y + height < line.y() - .006 || y > line.y() + line.height() + .006) continue;
                    var mapped = new DocumentLayout.Word(word.text(), x, y, width, height, word.confidence());
                    recovered.add(new DocumentLayout.Line(mapped.text(), x, y, width, height, mapped.confidence(),
                            line.blockId() + "-number-" + recovered.size(), List.of(mapped)));
                }
            }
            // A single result cannot explain a column; retain the original when recovery is incomplete.
            double span = recovered.stream().mapToDouble(n -> n.y() + n.height()).max().orElse(0)
                    - recovered.stream().mapToDouble(DocumentLayout.Line::y).min().orElse(0);
            if (recovered.size() < 2 || span < line.height() * .65) { output.add(line); continue; }
            output.addAll(recovered);
            String replacement = recovered.stream().map(DocumentLayout.Line::text).collect(java.util.stream.Collectors.joining("\n"));
            int offset = text.indexOf(line.text());
            if (offset >= 0) text = text.substring(0, offset) + replacement + text.substring(offset + line.text().length());
        }
        return new Result(List.copyOf(output), text);
    }
}
