package com.qpixel.edi.service.impl;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.awt.image.RescaleOp;

/** Gentle cleanup: no erosion or noise deletion that might erase vowel marks. */
final class OcrImagePreprocessor {
    static BufferedImage clean(BufferedImage source, boolean deskew, boolean contrast) {
        BufferedImage result = source;
        if (contrast) {
            int[] histogram = new int[256];
            for (int y = 0; y < source.getHeight(); y += 3)
                for (int x = 0; x < source.getWidth(); x += 3)
                    histogram[source.getRaster().getSample(x, y, 0)]++;
            int total = java.util.Arrays.stream(histogram).sum();
            int low = percentile(histogram, total / 100);
            int high = percentile(histogram, total * 99 / 100);
            // Avoid amplifying noise on blank pages or altering already high-contrast scans.
            if (high - low >= 60 && high - low < 200) {
                float scale = 255f / (high - low);
                result = new RescaleOp(scale, -low * scale, null).filter(source, null);
            }
        }
        if (deskew) {
            double angle = correctionAngle(result);
            if (Math.abs(angle) >= 0.4 && Math.abs(angle) < 5) result = rotate(result, angle);
        }
        return result;
    }

    static double correctionAngle(BufferedImage image) {
        int step = Math.max(1, image.getWidth() / 700);
        java.util.List<int[]> points = new java.util.ArrayList<>();
        for (int y = 0; y < image.getHeight(); y += step)
            for (int x = 0; x < image.getWidth(); x += step)
                if (image.getRaster().getSample(x, y, 0) < 110) points.add(new int[]{x / step, y / step});
        int sampledPixels = (image.getWidth() / step + 1) * (image.getHeight() / step + 1);
        if (points.size() < 100 || points.size() > sampledPixels * 0.35) return 0;
        double baseline = score(points, 0, image.getHeight() / step + 1);
        double best = baseline;
        double angle = 0;
        for (int i = -20; i <= 20; i++) {
            double candidate = i * 0.25;
            double score = score(points, candidate, image.getHeight() / step + 1);
            if (score > best) { best = score; angle = candidate; }
        }
        return best > baseline * 1.15 ? angle : 0;
    }

    private static double score(java.util.List<int[]> points, double angle, int height) {
        int[] rows = new int[height + 200];
        double slope = Math.tan(Math.toRadians(angle));
        for (int[] point : points) {
            int row = (int) Math.round(point[1] + slope * point[0]) + 100;
            if (row >= 0 && row < rows.length) rows[row]++;
        }
        double score = 0;
        for (int count : rows) score += (double) count * count;
        return score;
    }

    static BufferedImage rotate(BufferedImage image, double angle) {
        double radians = Math.toRadians(angle);
        int width = (int) Math.ceil(Math.abs(image.getWidth() * Math.cos(radians)) + Math.abs(image.getHeight() * Math.sin(radians)));
        int height = (int) Math.ceil(Math.abs(image.getHeight() * Math.cos(radians)) + Math.abs(image.getWidth() * Math.sin(radians)));
        BufferedImage result = new BufferedImage(width, height, BufferedImage.TYPE_BYTE_GRAY);
        Graphics2D graphics = result.createGraphics();
        try {
            graphics.setColor(Color.WHITE);
            graphics.fillRect(0, 0, width, height);
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            graphics.translate(width / 2.0, height / 2.0);
            graphics.rotate(radians);
            graphics.drawImage(image, -image.getWidth() / 2, -image.getHeight() / 2, null);
        } finally { graphics.dispose(); }
        return result;
    }

    private static int percentile(int[] histogram, int target) {
        int count = 0;
        for (int i = 0; i < histogram.length; i++) {
            count += histogram[i];
            if (count > target) return i;
        }
        return 255;
    }
}
