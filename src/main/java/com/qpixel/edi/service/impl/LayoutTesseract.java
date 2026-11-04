package com.qpixel.edi.service.impl;

import com.sun.jna.Pointer;
import net.sourceforge.tess4j.Tesseract;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Obtain hierarchy, words, confidence and plain text from the same recognition pass. */
final class LayoutTesseract extends Tesseract {
    private String dataPath = "";
    private boolean initialized;
    @Override public void setDatapath(String path) { super.setDatapath(path); dataPath = path; }
    record Result(String text, String tsv) {}
    void initialize() {
        if (initialized) return;
        init();
        setVariables();
        initialized = true;
    }
    int confidentOrientation(BufferedImage image, double minimumConfidence) throws IOException {
        LayoutTesseract detector = new LayoutTesseract();
        detector.setDatapath(dataPath); detector.setLanguage("osd"); detector.setOcrEngineMode(0); detector.setPageSegMode(0);
        try {
            detector.init(); detector.setImage(image, null);
            var degrees = java.nio.IntBuffer.allocate(1);
            var confidence = java.nio.FloatBuffer.allocate(1);
            int success = detector.getAPI().TessBaseAPIDetectOrientationScript(detector.getHandle(), degrees, confidence,
                    new com.sun.jna.ptr.PointerByReference(), java.nio.FloatBuffer.allocate(1));
            return success != 0 && confidence.get(0) >= minimumConfidence ? Math.floorMod(degrees.get(0), 360) : 0;
        } finally { if (detector.getHandle() != null) detector.dispose(); }
    }
    Result recognizeLayout(BufferedImage image) throws IOException {
        try {
            initialize();
            setImage(image, null);
            if (getAPI().TessBaseAPIRecognize(getHandle(), null) != 0)
                throw new IOException("Tesseract could not recognize this page");
            return new Result(read(getAPI().TessBaseAPIGetUTF8Text(getHandle())),
                    read(getAPI().TessBaseAPIGetTsvText(getHandle(), 0)));
        } catch (RuntimeException e) {
            throw new IOException("Tesseract recognition failed", e);
        }
    }
    void close() {
        if (getHandle() != null) {
            dispose();
        }
        initialized = false;
    }
    private String read(Pointer pointer) {
        if (pointer == null) return "";
        try { return pointer.getString(0, StandardCharsets.UTF_8.name()); }
        finally { getAPI().TessDeleteText(pointer); }
    }
}
