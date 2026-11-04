package com.qpixel.edi.service.impl;

import com.qpixel.edi.dto.DocumentLayout;
import org.apache.pdfbox.contentstream.operator.Operator;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSNumber;
import org.apache.pdfbox.pdfparser.PDFStreamParser;
import org.apache.pdfbox.pdfwriter.ContentStreamWriter;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.common.PDStream;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.state.RenderingMode;
import org.apache.pdfbox.util.Matrix;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import javax.imageio.ImageIO;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.List;

@Service
public class SearchablePdfService {
    private final String fontPath;
    public SearchablePdfService(@Value("${extraction.pdf-font:}") String fontPath) { this.fontPath = fontPath; }

    public void write(Path original, DocumentLayout layout, Path destination) throws IOException {
        try (PDDocument document = loadOriginal(original)) {
            boolean needsFont = layout.pages().stream().anyMatch(p -> "OCR".equals(p.source()) && !p.lines().isEmpty());
            PDType0Font font = needsFont ? PDType0Font.load(document, resolveFont().toFile()) : null;
            for (var pageLayout : layout.pages()) {
                if (pageLayout.page() < 1 || pageLayout.page() > document.getNumberOfPages())
                    throw new IOException("Layout page does not exist in original");
                // Genuine digital PDF pages already contain selectable text.
                if (!"OCR".equals(pageLayout.source()) || pageLayout.lines().isEmpty()) continue;
                PDPage page = document.getPage(pageLayout.page() - 1);
                removeInvisibleText(document, page);
                var box = page.getCropBox();
                boolean sideways = Math.floorMod(page.getRotation(), 180) != 0;
                float width = sideways ? box.getHeight() : box.getWidth();
                float height = sideways ? box.getWidth() : box.getHeight();
                try (PDPageContentStream stream = new PDPageContentStream(document, page,
                        PDPageContentStream.AppendMode.APPEND, true, true)) {
                    stream.transform(topLeftTransform(page));
                    for (var line : pageLayout.lines()) {
                        String value = supportedText(font, line.text());
                        if (value.isBlank() || line.width() <= 0 || line.height() <= 0) continue;
                        float size = (float) Math.max(1, line.height() * height * .85);
                        float textWidth = font.getStringWidth(value) / 1000 * size;
                        stream.beginText();
                        stream.setRenderingMode(RenderingMode.NEITHER);
                        stream.setFont(font, size);
                        stream.setHorizontalScaling((float) Math.max(1, Math.min(1000,
                                line.width() * width / Math.max(.01, textWidth) * 100)));
                        stream.setTextMatrix(new Matrix(1, 0, 0, -1,
                                (float) (line.x() * width), (float) ((line.y() + line.height() * .85) * height)));
                        stream.showText(value);
                        stream.endText();
                    }
                }
            }
            Files.createDirectories(destination.toAbsolutePath().getParent());
            Path temporary = Files.createTempFile(destination.toAbsolutePath().getParent(), "searchable-", ".pdf");
            try {
                document.save(temporary.toFile());
                Files.move(temporary, destination, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } finally { Files.deleteIfExists(temporary); }
        }
    }

    private static PDDocument loadOriginal(Path original) throws IOException {
        if (original.toString().toLowerCase(java.util.Locale.ROOT).endsWith(".pdf"))
            return PDDocument.load(original.toFile());
        var image = ImageIO.read(original.toFile());
        if (image == null) throw new IOException("Unsupported original image");
        PDDocument document = new PDDocument();
        PDPage page = new PDPage(new PDRectangle(image.getWidth() * 72f / 300, image.getHeight() * 72f / 300));
        document.addPage(page);
        try (PDPageContentStream stream = new PDPageContentStream(document, page)) {
            stream.drawImage(LosslessFactory.createFromImage(document, image), 0, 0,
                    page.getMediaBox().getWidth(), page.getMediaBox().getHeight());
        }
        return document;
    }

    private Path resolveFont() throws IOException {
        if (!fontPath.isBlank()) {
            Path path = Path.of(fontPath);
            if (!Files.isRegularFile(path)) throw new IOException("Searchable PDF font not found: " + path);
            return path;
        }
        for (String candidate : List.of("ocr-models/ArialUnicode.ttf",
                "/Library/Fonts/Arial Unicode.ttf", "/System/Library/Fonts/Supplemental/Arial Unicode.ttf")) {
            if (Files.isRegularFile(Path.of(candidate))) return Path.of(candidate);
        }
        throw new IOException("Set OCR_PDF_FONT to a Unicode TrueType font supporting Nepali and English");
    }

    private static String supportedText(PDType0Font font, String text) throws IOException {
        StringBuilder result = new StringBuilder();
        for (int cp : text.codePoints().toArray()) {
            if (Character.isISOControl(cp)) continue;
            if (cp == 0x200c || cp == 0x200d) continue;
            if (!font.hasGlyph(cp)) throw new IOException("PDF font has no glyph for U+" + Integer.toHexString(cp));
            result.appendCodePoint(cp);
        }
        return result.toString();
    }

    static Matrix topLeftTransform(PDPage page) {
        var box = page.getCropBox();
        return switch (Math.floorMod(page.getRotation(), 360)) {
            case 90 -> new Matrix(0, 1, 1, 0, box.getLowerLeftX(), box.getLowerLeftY());
            case 180 -> new Matrix(-1, 0, 0, 1, box.getUpperRightX(), box.getLowerLeftY());
            case 270 -> new Matrix(0, -1, -1, 0, box.getUpperRightX(), box.getUpperRightY());
            default -> new Matrix(1, 0, 0, -1, box.getLowerLeftX(), box.getUpperRightY());
        };
    }

    /** Replace an old invisible OCR layer while retaining visible text, drawings and images. */
    private static void removeInvisibleText(PDDocument document, PDPage page) throws IOException {
        PDFStreamParser parser = new PDFStreamParser(page);
        parser.parse();
        List<Object> tokens = new ArrayList<>();
        List<Object> operands = new ArrayList<>();
        ArrayDeque<Integer> modes = new ArrayDeque<>();
        int renderingMode = 0;
        boolean removed = false;
        for (Object token : parser.getTokens()) {
            if (!(token instanceof Operator operator)) { operands.add(token); continue; }
            String name = operator.getName();
            if ("q".equals(name)) modes.push(renderingMode);
            if ("Q".equals(name)) renderingMode = modes.isEmpty() ? 0 : modes.pop();
            if ("Tr".equals(name) && !operands.isEmpty() && operands.get(0) instanceof COSNumber number)
                renderingMode = number.intValue();
            if (renderingMode == 3 && List.of("Tj", "TJ", "'", "\"").contains(name)) {
                removed = true;
            } else { tokens.addAll(operands); tokens.add(token); }
            operands.clear();
        }
        if (removed) {
            PDStream content = new PDStream(document);
            try (var output = content.createOutputStream(COSName.FLATE_DECODE)) {
                new ContentStreamWriter(output).writeTokens(tokens);
            }
            page.setContents(content);
        }
    }
}
