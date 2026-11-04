package com.qpixel.edi.service.impl;

import com.qpixel.edi.dto.DocumentLayout;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

final class EmbeddedLayoutStripper extends PDFTextStripper {
    final List<DocumentLayout.Line> lines = new ArrayList<>();
    double width;
    double height;
    EmbeddedLayoutStripper() throws IOException { setSortByPosition(true); }
    @Override
    protected void writeString(String text, List<TextPosition> positions) throws IOException {
        if (!text.isBlank() && !positions.isEmpty()) {
            double left = positions.stream().mapToDouble(TextPosition::getXDirAdj).min().orElse(0);
            double top = positions.stream().mapToDouble(p -> p.getYDirAdj() - p.getHeightDir()).min().orElse(0);
            double right = positions.stream().mapToDouble(p -> p.getXDirAdj() + p.getWidthDirAdj()).max().orElse(left);
            double bottom = positions.stream().mapToDouble(TextPosition::getYDirAdj).max().orElse(top);
            List<DocumentLayout.Word> words = new ArrayList<>();
            StringBuilder token = new StringBuilder();
            double wordX = 0, wordY = 0, wordRight = 0, wordBottom = 0;
            TextPosition previous = null;
            for (TextPosition position : positions) {
                String character = position.getUnicode();
                boolean separator = character == null || character.isBlank() || previous != null
                        && position.getXDirAdj() - (previous.getXDirAdj() + previous.getWidthDirAdj())
                        > Math.max(1, position.getWidthOfSpace() * .6);
                if (separator && token.length() > 0) {
                    words.add(new DocumentLayout.Word(token.toString(), wordX / width, wordY / height,
                            (wordRight - wordX) / width, (wordBottom - wordY) / height, 1));
                    token.setLength(0);
                }
                if (character != null && !character.isBlank()) {
                    if (token.length() == 0) { wordX = position.getXDirAdj(); wordY = position.getYDirAdj() - position.getHeightDir(); }
                    token.append(character);
                    wordY = Math.min(wordY, position.getYDirAdj() - position.getHeightDir());
                    wordRight = position.getXDirAdj() + position.getWidthDirAdj();
                    wordBottom = position.getYDirAdj();
                }
                previous = position;
            }
            if (token.length() > 0) words.add(new DocumentLayout.Word(token.toString(), wordX / width, wordY / height,
                    (wordRight - wordX) / width, (wordBottom - wordY) / height, 1));
            lines.add(new DocumentLayout.Line(text, left / width, top / height,
                    (right - left) / width, (bottom - top) / height, 1, "", words));
        }
        super.writeString(text, positions);
    }
}
