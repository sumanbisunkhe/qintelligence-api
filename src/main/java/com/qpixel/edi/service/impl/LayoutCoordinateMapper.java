package com.qpixel.edi.service.impl;

import com.qpixel.edi.dto.DocumentLayout;
import java.util.function.Function;
import java.util.List;

final class LayoutCoordinateMapper {
    private static double[] clip(double[] box) {
        double left = Math.max(0, Math.min(1, box[0]));
        double top = Math.max(0, Math.min(1, box[1]));
        double right = Math.max(left, Math.min(1, box[0] + box[2]));
        double bottom = Math.max(top, Math.min(1, box[1] + box[3]));
        return new double[]{left, top, right - left, bottom - top};
    }
    static DocumentLayout.Page map(DocumentLayout.Page page, Function<double[], double[]> transform) {
        var lines = page.lines().stream().map(line -> {
            double[] b = clip(transform.apply(new double[]{line.x(), line.y(), line.width(), line.height()}));
            var words = (line.words() == null ? List.<DocumentLayout.Word>of() : line.words()).stream().map(word -> {
                double[] w = clip(transform.apply(new double[]{word.x(), word.y(), word.width(), word.height()}));
                return new DocumentLayout.Word(word.text(), w[0], w[1], w[2], w[3], word.confidence());
            }).toList();
            return new DocumentLayout.Line(line.text(), b[0], b[1], b[2], b[3], line.confidence(), line.blockId(), words);
        }).toList();
        var tables = (page.tables() == null ? List.<DocumentLayout.Table>of() : page.tables()).stream().map(table -> {
            double[] b = clip(transform.apply(new double[]{table.x(), table.y(), table.width(), table.height()}));
            var cells = table.cells().stream().map(cell -> {
                double[] c = clip(transform.apply(new double[]{cell.x(), cell.y(), cell.width(), cell.height()}));
                return new DocumentLayout.Cell(cell.row(), cell.column(), c[0], c[1], c[2], c[3], cell.text(), cell.confidence());
            }).toList();
            return new DocumentLayout.Table(table.id(), b[0], b[1], b[2], b[3], cells, table.needsReview());
        }).toList();
        return new DocumentLayout.Page(page.page(), page.width(), page.height(), page.source(), lines, List.of(), tables, "source");
    }
}
