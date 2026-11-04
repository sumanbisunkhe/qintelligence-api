package com.qpixel.edi.service.impl;

import com.qpixel.edi.dto.DocumentLayout;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Bounded second pass on weak ruled cells, using page coordinates throughout. */
final class TableCellRecovery {
    interface Recognizer { String tsv(BufferedImage crop) throws IOException; }

    static List<DocumentLayout.Line> recover(BufferedImage image, List<DocumentLayout.Table> tables,
                                             List<DocumentLayout.Line> original, Recognizer recognizer) throws IOException {
        var words = new ArrayList<>(original.stream().flatMap(l -> l.words().stream()).toList());
        boolean changed = false;
        int attempts = 0;
        for (var table : TableGridDetector.populate(tables, original)) for (var cell : table.cells()) {
            if (Thread.currentThread().isInterrupted()) throw new IOException("Cell OCR interrupted");
            if (attempts >= 32) break;
            if (!cell.text().isBlank() && cell.confidence() >= .75) continue;
            int x = Math.max(0, (int) Math.ceil(cell.x() * image.getWidth()) + 2);
            int y = Math.max(0, (int) Math.ceil(cell.y() * image.getHeight()) + 2);
            int w = Math.min(image.getWidth() - x, (int) (cell.width() * image.getWidth()) - 4);
            int h = Math.min(image.getHeight() - y, (int) (cell.height() * image.getHeight()) - 4);
            if (w < 12 || h < 12 || w * (double) h > image.getWidth() * (double) image.getHeight() * .2) continue;
            // Blank boxes must stay blank; avoid asking OCR to hallucinate on white paper.
            int ink = 0;
            for (int cy = y; cy < y + h; cy += 2) for (int cx = x; cx < x + w; cx += 2)
                if ((image.getRGB(cx, cy) & 255) < 140) ink++;
            if (ink < 8) continue;
            attempts++;
            int pad = 10;
            var crop = new BufferedImage(w + pad * 2, h + pad * 2, BufferedImage.TYPE_BYTE_GRAY);
            var g = crop.createGraphics();
            try { g.setColor(Color.WHITE); g.fillRect(0, 0, crop.getWidth(), crop.getHeight());
                g.drawImage(image, pad, pad, pad + w, pad + h, x, y, x + w, y + h, null);
            } finally { g.dispose(); }
            var recovered = TsvLayoutParser.parse(recognizer.tsv(crop), crop.getWidth(), crop.getHeight());
            var mapped = LayoutCoordinateMapper.map(new DocumentLayout.Page(1, crop.getWidth(), crop.getHeight(), "OCR", recovered),
                    box -> new double[]{(x - pad + box[0] * crop.getWidth()) / image.getWidth(),
                            (y - pad + box[1] * crop.getHeight()) / image.getHeight(),
                            box[2] * crop.getWidth() / image.getWidth(), box[3] * crop.getHeight() / image.getHeight()});
            var replacements = mapped.lines().stream().flatMap(l -> l.words().stream()).filter(word -> inside(word, cell)).toList();
            double score = replacements.stream().mapToDouble(DocumentLayout.Word::confidence).average().orElse(0);
            if (replacements.isEmpty() || score < .65 || (!cell.text().isBlank() && score < cell.confidence() + .08)) continue;
            words.removeIf(word -> inside(word, cell));
            words.addAll(replacements);
            changed = true;
        }
        if (!changed) return original;
        // Keep unaffected narrative lines intact; split only lines whose cell words changed.
        var result = new ArrayList<DocumentLayout.Line>();
        for (var line : original) {
            if (line.words().isEmpty() || line.words().stream().allMatch(words::contains)) {
                result.add(line); words.removeAll(line.words());
            }
        }
        for (var word : words) result.add(new DocumentLayout.Line(word.text(), word.x(), word.y(), word.width(),
                word.height(), word.confidence(), "", List.of(word)));
        return List.copyOf(result);
    }
    private static boolean inside(DocumentLayout.Word word, DocumentLayout.Cell cell) {
        double x = word.x() + word.width() / 2, y = word.y() + word.height() / 2;
        return x >= cell.x() && x < cell.x() + cell.width() && y >= cell.y() && y < cell.y() + cell.height();
    }
}
