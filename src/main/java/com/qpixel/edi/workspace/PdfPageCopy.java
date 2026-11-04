package com.qpixel.edi.workspace;

import java.io.IOException;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.multipdf.PDFCloneUtility;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;

/** Copies page-owned streams while the source document is still open. */
final class PdfPageCopy {
    private PdfPageCopy() {}

    static PDPage append(PDDocument destination, PDPage source) throws IOException {
        // Do not traverse the source page tree; resolve inherited properties first.
        var dictionary = new COSDictionary(source.getCOSObject());
        dictionary.removeItem(COSName.PARENT);
        dictionary.setItem(COSName.MEDIA_BOX, source.getMediaBox());
        dictionary.setItem(COSName.CROP_BOX, source.getCropBox());
        dictionary.setInt(COSName.ROTATE, source.getRotation());
        if (source.getResources() != null) dictionary.setItem(COSName.RESOURCES, source.getResources());
        // importPage copies content, but other entries (e.g. annotation appearances)
        // can still reference streams owned by the source's scratch file.
        var copy = new PDPage((COSDictionary) new PDFCloneUtility(destination).cloneForNewDocument(dictionary));
        destination.addPage(copy);
        return copy;
    }
}
