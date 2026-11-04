package com.qpixel.edi.service.impl;

import com.qpixel.edi.dto.ClaimFormData;
import com.qpixel.edi.dto.DocumentLayout;
import com.qpixel.edi.dto.FieldData;
import com.qpixel.edi.entity.DocumentType;
import com.qpixel.edi.service.QuickExtractionService;
import jakarta.annotation.PostConstruct;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.PDXObject;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

@Service
public class QuickExtractionServiceImpl implements QuickExtractionService, DisposableBean {
    private static final Logger log = LoggerFactory.getLogger(QuickExtractionServiceImpl.class);
    private static final String PAGE_BREAK = "[PAGE_BREAK]";
    private static final String SOURCE_EMBEDDED = "EMBEDDED_TEXT";
    private static final String SOURCE_OCR = "OCR";
    private static final String SOURCE_MIXED = "MIXED";
    /**
     * Confidence reported for text that did not come from a successful OCR
     * pass (embedded-layer fallback). Low enough to route the document to
     * manual review instead of auto-approving stale text.
     */
    private static final double FALLBACK_CONFIDENCE = 0.5;
    /**
     * A page whose raster images cover the sheet at this effective resolution
     * is treated as a scan. Scanned pages always go through Tesseract, even
     * when they carry an embedded text layer, because that layer is usually a
     * stale, often English-only OCR pass that drops Devanagari text.
     */
    private static final double SCANNED_PAGE_MIN_EFFECTIVE_DPI = 100.0;
    /** Tesseract accuracy on Devanagari degrades below this image width. */
    private static final int OCR_MIN_WIDTH = 2000;

    @Value("${extraction.deskew:true}")
    private boolean deskew = true;
    @Value("${extraction.contrast:true}")
    private boolean contrast = true;
    @Value("${extraction.page-seg-mode:1}")
    private int pageSegMode = 1;
    @Value("${extraction.orientation-min-confidence:12}")
    private double orientationMinConfidence = 12;
    @Value("${extraction.thresholding-method:2}")
    private int thresholdingMethod = 2;
    @Value("${extraction.regions-file:}")
    private String regionsFile = "";
    private volatile List<OcrRegion> regions;

    private final String tessDataPath;
    private final String tessLanguage;
    private final int ocrDpi;
    private final int minEmbeddedChars;
    private final ThreadLocal<LayoutTesseract> tesseractThreadLocal;
    private final ThreadLocal<LayoutTesseract> numberTesseractThreadLocal;
    private final Set<LayoutTesseract> activeTesseracts = ConcurrentHashMap.newKeySet();
    private final ExecutorService pagePool;
    @Value("${extraction.page-timeout-seconds:120}")
    private long pageTimeoutSeconds=120;

    public QuickExtractionServiceImpl(
            @Value("${tesseract.datapath:}") String tessDataPath,
            @Value("${tesseract.language:nep+eng}") String tessLanguage,
            @Value("${extraction.ocr-dpi:300}") int ocrDpi,
            @Value("${extraction.min-embedded-chars:20}") int minEmbeddedChars) {
        this.tessDataPath = tessDataPath;
        this.tessLanguage = tessLanguage;
        this.ocrDpi = ocrDpi;
        this.minEmbeddedChars = minEmbeddedChars;
        ensureTesseractNativeLibraryPath();
        int poolSize = Math.max(2, Math.min(8, Runtime.getRuntime().availableProcessors() / 2));
        this.pagePool = Executors.newFixedThreadPool(poolSize, runnable -> {
            Thread thread = new Thread(runnable, "ocr-page-");
            thread.setDaemon(true);
            return thread;
        });
        this.tesseractThreadLocal = ThreadLocal.withInitial(this::newTesseract);
        this.numberTesseractThreadLocal = ThreadLocal.withInitial(() -> newTesseract("hin", 6));
    }

    @PostConstruct
    void validateOcrConfiguration() {
        if (!Set.of(1, 3, 4, 6, 11).contains(pageSegMode)
                || thresholdingMethod < 0 || thresholdingMethod > 2
                || ocrDpi < 72 || ocrDpi > 600
                || !Double.isFinite(orientationMinConfidence) || orientationMinConfidence < 0) {
            throw new IllegalArgumentException("Invalid OCR settings: use page mode 1, 3, 4, 6 or 11, "
                    + "threshold method 0–2, DPI 72–600 and a nonnegative orientation confidence");
        }
        regionProfile();
        log.info("OCR configured: languages={}, modelDirectory={}, DPI={}, pageMode={}, deskew={}, contrast={}",
                tessLanguage, resolveTessDataPath(), ocrDpi, pageSegMode, deskew, contrast);
    }

    private LayoutTesseract newTesseract() {
        return newTesseract(tessLanguage, pageSegMode == 1 ? 3 : pageSegMode);
    }

    private LayoutTesseract newTesseract(String language, int segmentationMode) {
        LayoutTesseract instance = new LayoutTesseract();
        String resolvedTessDataPath = resolveTessDataPath();
        if (!resolvedTessDataPath.isBlank()) {
            instance.setDatapath(resolvedTessDataPath);
        }
        instance.setLanguage(language);
        instance.setOcrEngineMode(1); // OEM_LSTM_ONLY
        // Orientation detection needs osd.traineddata; preserve compatibility with custom model folders.
        instance.setPageSegMode(segmentationMode);
        instance.setTessVariable("thresholding_method", Integer.toString(thresholdingMethod));
        instance.setTessVariable("user_defined_dpi", Integer.toString(ocrDpi));
        // Scanner PDFs splinter words ("ai l'", "m aha") without this; keeping
        // interword spaces also preserves Devanagari word boundaries.
        instance.setTessVariable("preserve_interword_spaces", "1");
        instance.initialize();
        activeTesseracts.add(instance);
        return instance;
    }

    private String resolveTessDataPath() {
        if (tessDataPath != null && !tessDataPath.isBlank()) {
            return tessDataPath;
        }
        String environmentPath = System.getenv("TESSDATA_PREFIX");
        if (environmentPath != null && !environmentPath.isBlank()) {
            return environmentPath;
        }
        Path bestModels = Path.of("ocr-models", "tessdata_best").toAbsolutePath();
        if (Arrays.stream(tessLanguage.split("\\+")).allMatch(language ->
                Files.isRegularFile(bestModels.resolve(language + ".traineddata")))) {
            return bestModels.toString();
        }
        String[] commonPaths = {
                "/opt/homebrew/share/tessdata",
                "/usr/local/share/tessdata",
                "C:/Program Files/Tesseract-OCR/tessdata"
        };
        for (String path : commonPaths) {
            if (Files.isDirectory(Path.of(path))) {
                return path;
            }
        }
        return "";
    }

    /**
     * Makes Tess4J able to load {@code libtesseract} on machines where it
     * lives outside the default native search path (notably macOS Homebrew:
     * {@code /opt/homebrew/lib} on Apple Silicon, {@code /usr/local/lib} on
     * Intel). JNA evaluates {@code jna.library.path} when the library is first
     * loaded, so setting it here — before any OCR call — is in time. An
     * explicitly configured path is left untouched, as is any directory
     * without a Tesseract library.
     */
    private static void ensureTesseractNativeLibraryPath() {
        String configured = System.getProperty("jna.library.path", "");
        String separator = System.getProperty("path.separator", ":");
        String[] candidates = {"/opt/homebrew/lib", "/usr/local/lib"};
        StringBuilder updated = new StringBuilder(configured);
        for (String dir : candidates) {
            if (configured.contains(dir)) {
                continue;
            }
            boolean hasLibrary = Files.isRegularFile(Path.of(dir, "libtesseract.dylib"))
                    || Files.isRegularFile(Path.of(dir, "libtesseract.so"));
            if (!hasLibrary) {
                continue;
            }
            if (updated.length() > 0) {
                updated.append(separator);
            }
            updated.append(dir);
        }
        if (updated.length() != configured.length()) {
            System.setProperty("jna.library.path", updated.toString());
            log.info("Added Tesseract native library path: {}", updated);
        }
    }

    /**
     * Probes whether the Tesseract native library can actually be loaded.
     * Touching {@code TessAPI} triggers JNA's load; a missing/broken native
     * library surfaces as a {@link LinkageError}. Callers use this to fall
     * back to embedded text instead of failing the whole document.
     */
    static boolean isOcrEngineAvailable() {
        try {
            Class.forName("net.sourceforge.tess4j.TessAPI");
            return true;
        } catch (LinkageError | ClassNotFoundException e) {
            log.error("Tesseract native library (libtesseract) could not be loaded. "
                    + "Install Tesseract and make its library resolvable "
                    + "(e.g. -Djna.library.path=/opt/homebrew/lib). "
                    + "Falling back to embedded PDF text.", e);
            return false;
        }
    }

    @Override
    public ClaimFormData quickExtract(MultipartFile file, UUID documentId, DocumentType documentType) throws IOException {
        String filename = file.getOriginalFilename();
        try (InputStream in = file.getInputStream()) {
            return extract(filename, in, documentId, documentType, null);
        }
    }

    @Override
    public ClaimFormData quickExtract(Path filePath, UUID documentId, DocumentType documentType) throws IOException {
        return quickExtract(filePath, documentId, documentType, null);
    }

    @Override
    public ClaimFormData quickExtract(Path filePath, UUID documentId, DocumentType documentType,
                                      Progress progress) throws IOException {
        String filename = filePath.getFileName().toString();
        try (InputStream in = Files.newInputStream(filePath)) {
            return extract(filename, in, documentId, documentType, progress);
        }
    }

    private ClaimFormData extract(String filename, InputStream inputStream, UUID documentId,
                                  DocumentType documentType, Progress progress) throws IOException {
        ExtractionResult result = extractText(filename, inputStream, progress);
        String type = DocumentTypeExtractor.extract(result.text()).toValue();
        report(progress, 80);
        ClaimFormData claim = buildClaimFormData(result.text(), result.source(), result.confidence(), documentId, type);
        if (!result.pages().isEmpty()) {
            DocumentLayout layout = new DocumentLayout("normalized-top-left", PageCategoryClassifier.classifyPages(result.pages().stream().map(LayoutAnalyzer::analyze).toList()));
            FieldData layoutField = new FieldData();
            layoutField.setValue(layout);
            layoutField.setConfidence(result.confidence());
            boolean layoutNeedsReview = layout.pages().stream().flatMap(page -> page.blocks().stream())
                    .anyMatch(DocumentLayout.Block::needsReview);
            layoutField.setNeedsReview(layoutNeedsReview);
            claim.getFields().put("layout", layoutField);
            FieldData spacedText = new FieldData();
            spacedText.setValue(LayoutTextFormatter.format(layout));
            spacedText.setConfidence(result.confidence());
            spacedText.setNeedsReview(layoutNeedsReview);
            claim.getFields().put("layoutText", spacedText);
        }
        report(progress, 100);
        return claim;
    }

    private static void report(Progress progress, int percent) {
        if (progress != null) {
            try {
                progress.report(Math.max(0, Math.min(100, percent)));
            } catch (RuntimeException ignored) {
                // progress reporting must never abort extraction
            }
        }
    }

    private ExtractionResult extractText(String filename, InputStream inputStream, Progress progress) throws IOException {
        if (filename != null && filename.toLowerCase().endsWith(".pdf")) {
            return extractTextFromPdf(inputStream, progress);
        }
        // Image path has no pages to count, so report a coarse ramp so the UI
        // still shows a live percentage while OCR + field extraction runs.
        report(progress, 20);
        BufferedImage image = ImageIO.read(inputStream);
        if (image == null) {
            throw new IOException("Unable to read image from uploaded file");
        }
        if (!isOcrEngineAvailable()) {
            throw new IOException("OCR engine unavailable: image uploads require the Tesseract native library");
        }
        ExtractionResult r = ocrPage(image, 1);
        report(progress, 55);
        return r;
    }

    private ExtractionResult extractTextFromPdf(InputStream inputStream, Progress progress) throws IOException {
        try (PDDocument document = PDDocument.load(inputStream)) {
            int pageCount = document.getNumberOfPages();
            EmbeddedLayoutStripper textStripper = new EmbeddedLayoutStripper();
            List<DocumentLayout.Page> embeddedLayouts = new ArrayList<>();
            List<String> embeddedPages = new ArrayList<>(pageCount);
            PDFRenderer layoutRenderer = new PDFRenderer(document);
            for (int page = 1; page <= pageCount; page++) {
                textStripper.setStartPage(page);
                textStripper.setEndPage(page);
                var pdfPage = document.getPage(page - 1);
                var box = pdfPage.getCropBox();
                boolean sideways = Math.floorMod(pdfPage.getRotation(), 180) != 0;
                textStripper.width = sideways ? box.getHeight() : box.getWidth();
                textStripper.height = sideways ? box.getWidth() : box.getHeight();
                textStripper.lines.clear();
                embeddedPages.add(textStripper.getText(document));
                List<DocumentLayout.Table> digitalTables = List.of();
                if (isMeaningful(embeddedPages.get(page - 1)) && !pageLooksScanned(pdfPage)) {
                    // Read cell geometry from printed borders but keep the original digital
                    // words and their exact values; digital tables do not need OCR retries.
                    try {
                        digitalTables = TableGridDetector.detect(layoutRenderer.renderImageWithDPI(page - 1, 144, ImageType.GRAY),
                                textStripper.lines);
                    } catch (IOException e) {
                        log.warn("Digital table geometry unavailable on page {}; retaining text", page, e);
                    }
                }
                embeddedLayouts.add(new DocumentLayout.Page(page, textStripper.width, textStripper.height,
                        SOURCE_EMBEDDED, List.copyOf(textStripper.lines), List.of(), digitalTables, "source"));
            }

            // Per-page routing: trust the embedded text layer only on genuine
            // digital pages. Scanned (image-dominant) pages are always OCRed
            // with nep+eng, since their embedded layer — when one exists — is
            // a stale, frequently English-only OCR pass that drops Nepali text.
            List<Integer> ocrPageIndexes = new ArrayList<>(pageCount);
            for (int pageIndex = 0; pageIndex < pageCount; pageIndex++) {
                final int pageNumber = pageIndex + 1;
                if (regionProfile().stream().anyMatch(region -> region.page() == pageNumber)
                        || !isMeaningful(embeddedPages.get(pageIndex))
                        || pageLooksScanned(document.getPage(pageIndex))) {
                    ocrPageIndexes.add(pageIndex);
                }
            }

            if (ocrPageIndexes.isEmpty()) {
                // Fast path: genuine digital document, no OCR needed.
                return new ExtractionResult(joinPages(embeddedPages), SOURCE_EMBEDDED, 1.0, embeddedLayouts);
            }

            if (!isOcrEngineAvailable()) {
                // The Tesseract native library is missing/broken on this
                // machine: keep the document flowing with embedded text at a
                // review-forcing confidence instead of failing it outright.
                return new ExtractionResult(joinPages(embeddedPages), SOURCE_EMBEDDED, FALLBACK_CONFIDENCE, embeddedLayouts);
            }

            // Slow path: render the scanned pages, then OCR them in parallel.
            PDFRenderer renderer = new PDFRenderer(document);
            // Bound rendered images and concurrent best-model passes to two pages per document.
            Map<Integer, ExtractionResult> ocrResults = new HashMap<>(ocrPageIndexes.size());
            Map<Integer, Boolean> ocrFailed = new HashMap<>(ocrPageIndexes.size());
            for (int offset = 0; offset < ocrPageIndexes.size(); offset += 2) {
                int end = Math.min(offset + 2, ocrPageIndexes.size());
                List<Future<ExtractionResult>> futures = new ArrayList<>(2);
                for (int i = offset; i < end; i++) {
                    int pageIndex = ocrPageIndexes.get(i);
                    BufferedImage pageImage = renderer.renderImageWithDPI(pageIndex, ocrDpi, ImageType.GRAY);
                    futures.add(pagePool.submit(() -> ocrPage(pageImage, pageIndex + 1)));
                }
                for (int i = offset; i < end; i++) {
                    int pageIndex = ocrPageIndexes.get(i);
                    try {
                        ocrResults.put(pageIndex, await(futures.get(i - offset)));
                    } catch (IOException e) {
                        log.warn("OCR failed for page {}, falling back to embedded text", pageIndex + 1, e);
                        ocrFailed.put(pageIndex, Boolean.TRUE);
                    }
                    report(progress, 20 + (int) ((i + 1) / (double) ocrPageIndexes.size() * 60));
                }
            }

            StringBuilder combined = new StringBuilder();
            List<DocumentLayout.Page> layouts = new ArrayList<>();
            double confidenceSum = 0;
            boolean usedEmbedded = false;
            boolean usedOcr = false;
            for (int pageIndex = 0; pageIndex < pageCount; pageIndex++) {
                if (combined.length() > 0) {
                    combined.append("\n\n").append(PAGE_BREAK).append("\n\n");
                }
                ExtractionResult ocr = ocrResults.get(pageIndex);
                // A scan's OCR layer can omit an entire licence card despite returning
                // text elsewhere on the page. Retain independently recognizable digital
                // licence evidence and its details instead of silently discarding them.
                if (ocr != null && !ocr.text().isBlank()
                        && "DRIVING_LICENSE".equals(PageCategoryClassifier.classify(embeddedLayouts.get(pageIndex)).category().code())) {
                    DocumentLayout.Page retained = retainDigitalLicence(embeddedLayouts.get(pageIndex),
                            ocr.pages().isEmpty() ? null : ocr.pages().get(0));
                    layouts.add(retained);
                    combined.append(retained.lines().stream().map(DocumentLayout.Line::text)
                            .collect(java.util.stream.Collectors.joining("\n")));
                    confidenceSum += Math.min(.7, ocr.confidence());
                    usedEmbedded = true;
                    usedOcr = true;
                    continue;
                }
                layouts.add(ocr != null && !ocr.text().isBlank() && !ocr.pages().isEmpty()
                        ? ocr.pages().get(0) : embeddedLayouts.get(pageIndex));
                if (ocr == null && !ocrFailed.containsKey(pageIndex)) {
                    combined.append(embeddedPages.get(pageIndex));
                    confidenceSum += 1.0;
                    usedEmbedded = true;
                } else if (ocr != null && !ocr.text().isBlank()) {
                    combined.append(ocr.text());
                    confidenceSum += ocr.confidence();
                    usedOcr = true;
                } else if (isMeaningful(embeddedPages.get(pageIndex))) {
                    // OCR found nothing (e.g. a photo-only page) or failed for
                    // this page; keep the embedded layer rather than losing
                    // the page entirely.
                    combined.append(embeddedPages.get(pageIndex));
                    confidenceSum += ocrFailed.containsKey(pageIndex) ? FALLBACK_CONFIDENCE : 1.0;
                    usedEmbedded = true;
                } else {
                    combined.append(ocr == null ? "" : ocr.text());
                    confidenceSum += ocr == null ? FALLBACK_CONFIDENCE : ocr.confidence();
                    usedOcr = true;
                }
            }
            double confidence = pageCount == 0 ? 0.0 : confidenceSum / pageCount;
            String source = usedOcr && usedEmbedded ? SOURCE_MIXED
                    : usedOcr ? SOURCE_OCR : SOURCE_EMBEDDED;
            return new ExtractionResult(combined.toString(), source, confidence, layouts);
        }
    }

    static DocumentLayout.Page retainDigitalLicence(DocumentLayout.Page embedded, DocumentLayout.Page ocr) {
        List<DocumentLayout.Line> lines = new ArrayList<>(embedded.lines());
        String digitalText = embedded.lines().stream().map(DocumentLayout.Line::text)
                .map(QuickExtractionServiceImpl::comparisonText).collect(java.util.stream.Collectors.joining(" "));
        if (ocr != null) {
            for (var line : ocr.lines()) {
                String candidate = comparisonText(line.text());
                if (!candidate.isBlank() && !digitalText.contains(candidate)) lines.add(line);
            }
        }
        lines.sort(java.util.Comparator.comparingDouble(DocumentLayout.Line::y)
                .thenComparingDouble(DocumentLayout.Line::x));
        return new DocumentLayout.Page(embedded.page(), embedded.width(), embedded.height(), SOURCE_MIXED, List.copyOf(lines));
    }

    private static String comparisonText(String text) {
        return java.text.Normalizer.normalize(text == null ? "" : text, java.text.Normalizer.Form.NFKC)
                .toUpperCase(java.util.Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").strip();
    }

    private static String joinPages(List<String> pages) {
        StringBuilder combined = new StringBuilder();
        for (String page : pages) {
            if (combined.length() > 0) {
                combined.append("\n\n").append(PAGE_BREAK).append("\n\n");
            }
            combined.append(page);
        }
        return combined.toString();
    }

    /**
     * Returns {@code true} when the page is dominated by raster images, i.e.
     * it is a scan (or a photo) rather than a genuine digital text page. The
     * check compares the total embedded image pixels against the page area:
     * a full-page scan resolves to hundreds of effective DPI while a digital
     * page with a logo resolves to a small fraction of that.
     */
    static boolean pageLooksScanned(PDPage page) {
        try {
            PDResources resources = page.getResources();
            if (resources == null) {
                return false;
            }
            double imagePixels = 0;
            for (COSName name : resources.getXObjectNames()) {
                PDXObject xObject = resources.getXObject(name);
                if (xObject instanceof PDImageXObject image) {
                    imagePixels += (double) image.getWidth() * image.getHeight();
                }
            }
            if (imagePixels <= 0) {
                return false;
            }
            PDRectangle mediaBox = page.getMediaBox();
            double pageAreaSqIn = (mediaBox.getWidth() / 72.0) * (mediaBox.getHeight() / 72.0);
            if (pageAreaSqIn <= 0) {
                return false;
            }
            return Math.sqrt(imagePixels / pageAreaSqIn) >= SCANNED_PAGE_MIN_EFFECTIVE_DPI;
        } catch (IOException | RuntimeException e) {
            // Detection must never break extraction; fall back to the
            // embedded-text meaningfulness check performed by the caller.
            return false;
        }
    }

    private ExtractionResult await(Future<ExtractionResult> future) throws IOException {
        try {
            return future.get(pageTimeoutSeconds, java.util.concurrent.TimeUnit.SECONDS);
        } catch (java.util.concurrent.TimeoutException e) {
            future.cancel(true);
            throw new IOException("OCR page exceeded processing timeout",e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while OCR was running", e);
        } catch (java.util.concurrent.ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof UncheckedIOException uio) {
                throw uio.getCause();
            }
            if (cause instanceof IOException io) {
                throw io;
            }
            throw new IOException("OCR failed", cause);
        }
    }

    /**
     * Runs a single Tesseract pass with line-level confidence and reading order.
     * Iterator lines preserve labels on rotated pages. When the text iterator
     * yields nothing — which happens for complex scripts such as Devanagari at
     * low confidence — it falls back to full-text OCR so content is not lost.
     */
    private List<OcrRegion> regionProfile() {
        if (regions != null) return regions;
        synchronized (this) {
            if (regions == null) {
                if (regionsFile.isBlank()) regions = List.of();
                else {
                    try {
                        regions = Arrays.asList(new tools.jackson.databind.ObjectMapper().readValue(
                                Files.readString(Path.of(regionsFile)), OcrRegion[].class));
                    } catch (Exception e) {
                        throw new IllegalArgumentException("Cannot load OCR region profile: " + regionsFile, e);
                    }
                }
            }
        }
        return regions;
    }

    private ExtractionResult ocrPage(BufferedImage image, int pageNumber) {
        List<OcrRegion> pageRegions = regionProfile().stream().filter(r -> r.page() == pageNumber).toList();
        if (pageRegions.isEmpty()) {
            ExtractionResult result = ocrOnce(image);
            return new ExtractionResult(result.text(), result.source(), result.confidence(),
                    result.pages().stream().map(p -> new DocumentLayout.Page(pageNumber, image.getWidth(),
                            image.getHeight(), SOURCE_OCR, p.lines(), List.of(), p.tables(), "source")).toList());
        }
        // Keep the original page coordinates for fixed layouts; deskew each crop individually.
        StringBuilder text = new StringBuilder();
        double weightedConfidence = 0;
        int characters = 0;
        List<DocumentLayout.Line> regionLines = new ArrayList<>();
        for (OcrRegion region : pageRegions) {
            int x = (int) (region.x() * image.getWidth());
            int y = (int) (region.y() * image.getHeight());
            int width = Math.max(1, Math.min(image.getWidth() - x, (int) Math.round(region.width() * image.getWidth())));
            int height = Math.max(1, Math.min(image.getHeight() - y, (int) Math.round(region.height() * image.getHeight())));
            BufferedImage crop = image.getSubimage(x, y, width, height);
            // A 300 DPI cell already has adequate resolution; do not enlarge every cell to page width.
            BufferedImage grayCrop = prepareForOcr(crop, crop.getWidth());
            BufferedImage bordered = new BufferedImage(grayCrop.getWidth() + 20, grayCrop.getHeight() + 20,
                    BufferedImage.TYPE_BYTE_GRAY);
            Graphics2D graphics = bordered.createGraphics();
            try {
                graphics.setColor(java.awt.Color.WHITE);
                graphics.fillRect(0, 0, bordered.getWidth(), bordered.getHeight());
                graphics.drawImage(grayCrop, 10, 10, null);
            } finally { graphics.dispose(); }
            ExtractionResult result = recognizeImage(bordered, region.psm(), false);
            for (var page : result.pages()) {
                var mapped = LayoutCoordinateMapper.map(page, box -> new double[]{
                        (x - 10 + box[0] * bordered.getWidth()) / image.getWidth(),
                        (y - 10 + box[1] * bordered.getHeight()) / image.getHeight(),
                        box[2] * bordered.getWidth() / image.getWidth(),
                        box[3] * bordered.getHeight() / image.getHeight()});
                regionLines.addAll(mapped.lines());
            }
            if (text.length() > 0) text.append('\n');
            text.append(result.text());
            int length = result.text().length();
            weightedConfidence += length * result.confidence();
            characters += length;
        }
        return new ExtractionResult(text.toString(), SOURCE_OCR, characters == 0 ? 0 : weightedConfidence / characters,
                List.of(new DocumentLayout.Page(pageNumber, image.getWidth(), image.getHeight(), SOURCE_OCR, regionLines)));
    }

    private ExtractionResult ocrOnce(BufferedImage image) {
        return recognizeImage(image, null, true);
    }

    private ExtractionResult recognizeImage(BufferedImage image, Integer psm, boolean upscale) {
        BufferedImage prepared = upscale ? prepareForOcr(image) : prepareForOcr(image, image.getWidth());
        BufferedImage contrasted = OcrImagePreprocessor.clean(prepared, false, contrast);
        double rotation = 0;
        if (psm == null && pageSegMode == 1 && Files.isRegularFile(Path.of(resolveTessDataPath(), "osd.traineddata"))) {
            try { rotation = -tesseractThreadLocal.get().confidentOrientation(contrasted, orientationMinConfidence); }
            catch (IOException e) { log.warn("Orientation uncertain; retaining original orientation", e); }
        }
        BufferedImage oriented = rotation == 0 ? contrasted : OcrImagePreprocessor.rotate(contrasted, rotation);
        double tilt = deskew ? OcrImagePreprocessor.correctionAngle(oriented) : 0;
        if (Math.abs(tilt) < .4 || Math.abs(tilt) >= 5) tilt = 0;
        BufferedImage cleaned = tilt == 0 ? oriented : OcrImagePreprocessor.rotate(oriented, tilt);
        double angle = rotation + tilt;
        ExtractionResult result = recognize(cleaned, psm);
        double radians = Math.toRadians(angle);
        List<DocumentLayout.Page> pages = result.pages().stream().map(page -> LayoutCoordinateMapper.map(page, bounds -> {
            double minX = Double.POSITIVE_INFINITY, minY = Double.POSITIVE_INFINITY;
            double maxX = Double.NEGATIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY;
            for (double x : new double[]{bounds[0], bounds[0] + bounds[2]})
                for (double y : new double[]{bounds[1], bounds[1] + bounds[3]}) {
                    double dx = x * cleaned.getWidth() - cleaned.getWidth() / 2.0;
                    double dy = y * cleaned.getHeight() - cleaned.getHeight() / 2.0;
                    double originalX = (Math.cos(radians) * dx + Math.sin(radians) * dy + prepared.getWidth() / 2.0) / prepared.getWidth();
                    double originalY = (-Math.sin(radians) * dx + Math.cos(radians) * dy + prepared.getHeight() / 2.0) / prepared.getHeight();
                    minX = Math.min(minX, originalX); maxX = Math.max(maxX, originalX);
                    minY = Math.min(minY, originalY); maxY = Math.max(maxY, originalY);
                }
            return new double[]{minX, minY, maxX - minX, maxY - minY};
        })).map(page -> new DocumentLayout.Page(1, image.getWidth(), image.getHeight(), SOURCE_OCR,
                page.lines(), List.of(), page.tables(), "source")).toList();
        return new ExtractionResult(result.text(), result.source(), result.confidence(), pages);
    }

    private ExtractionResult recognize(BufferedImage prepared, Integer psm) {
        LayoutTesseract engine = tesseractThreadLocal.get();
        if (psm != null) engine.setPageSegMode(psm);
        try {
            // Locate cells on the unmodified scan, then suppress long printed rules
            // for recognition. Passing heavy grid lines to Tesseract commonly
            // merges adjacent columns and corrupts row reading order.
            var tables = TableGridDetector.detect(prepared, List.of());
            BufferedImage ocrImage = TableGridDetector.withoutRules(prepared);
            LayoutTesseract.Result recognized = engine.recognizeLayout(ocrImage);
            var lines = TsvLayoutParser.parse(recognized.tsv(), prepared.getWidth(), prepared.getHeight());
            String text = recognized.text().replaceAll("[\\r\\n]+$", "");
            if (tessLanguage.contains("nep") && Files.isRegularFile(Path.of(resolveTessDataPath(), "hin.traineddata"))) {
                LayoutTesseract numbers = numberTesseractThreadLocal.get();
                numbers.setPageSegMode(6);
                try {
                    var recovered = NepaliNumberColumns.recover(ocrImage, lines, text,
                            crop -> numbers.recognizeLayout(crop).tsv());
                    lines = recovered.lines(); text = recovered.text();
                } catch (IOException e) {
                    log.warn("Number column recovery failed; retaining original OCR", e);
                }
            }
            if (!tables.isEmpty()) {
                engine.setPageSegMode(6);
                try {
                    lines = TableCellRecovery.recover(ocrImage, tables, lines,
                            crop -> engine.recognizeLayout(crop).tsv());
                    // Keep raw extraction and the structured view consistent after recovery.
                    var recoveredPage = new DocumentLayout.Page(1, prepared.getWidth(), prepared.getHeight(),
                            SOURCE_OCR, lines, List.of(), TableGridDetector.populate(tables, lines), "source");
                    text = LayoutTextFormatter.format(new DocumentLayout("normalized-top-left",
                            List.of(LayoutAnalyzer.analyze(recoveredPage)))).strip();
                } catch (IOException e) {
                    log.warn("Table cell recovery failed; retaining page OCR", e);
                } finally {
                    engine.setPageSegMode(psm != null ? psm : pageSegMode == 1 ? 3 : pageSegMode);
                }
            }
            var words = lines.stream().flatMap(line -> line.words().stream()).toList();
            int characters = words.stream().mapToInt(word -> word.text().length()).sum();
            double confidence = words.stream().mapToDouble(word -> word.confidence() * word.text().length()).sum() / Math.max(1, characters);
            tables = TableGridDetector.populate(tables, lines);
            var page = new DocumentLayout.Page(1, prepared.getWidth(), prepared.getHeight(), SOURCE_OCR,
                    lines, List.of(), tables, "source");
            return new ExtractionResult(text, SOURCE_OCR, confidence, List.of(page));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } finally {
            if (psm != null) {
                engine.setPageSegMode(pageSegMode == 1 ? 3 : pageSegMode);
            }
        }
    }

    /**
     * Normalizes an image for Tesseract: grayscale plus an upscale of small
     * inputs (phone photos, low-res scans). Devanagari recognition degrades
     * sharply below ~300 DPI, so narrow images are scaled bicubically to a
     * minimum width before OCR.
     */
    static BufferedImage prepareForOcr(BufferedImage image) {
        return prepareForOcr(image, OCR_MIN_WIDTH);
    }

    private static BufferedImage prepareForOcr(BufferedImage image, int minimumWidth) {
        BufferedImage gray = image;
        if (image.getType() != BufferedImage.TYPE_BYTE_GRAY) {
            gray = new BufferedImage(image.getWidth(), image.getHeight(), BufferedImage.TYPE_BYTE_GRAY);
            Graphics2D graphics = gray.createGraphics();
            try {
                graphics.setColor(java.awt.Color.WHITE);
                graphics.fillRect(0, 0, gray.getWidth(), gray.getHeight());
                graphics.drawImage(image, 0, 0, null);
            } finally {
                graphics.dispose();
            }
        }
        if (gray.getWidth() >= minimumWidth) {
            return gray;
        }
        double scale = (double) minimumWidth / gray.getWidth();
        int scaledWidth = minimumWidth;
        int scaledHeight = Math.max(1, (int) Math.round(gray.getHeight() * scale));
        BufferedImage scaled = new BufferedImage(scaledWidth, scaledHeight, BufferedImage.TYPE_BYTE_GRAY);
        Graphics2D graphics = scaled.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                    RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            graphics.drawImage(gray, 0, 0, scaledWidth, scaledHeight, null);
        } finally {
            graphics.dispose();
        }
        return scaled;
    }

    private boolean isMeaningful(String text) {
        if (text == null) {
            return false;
        }
        int alphanumeric = 0;
        for (int i = 0; i < text.length(); i++) {
            if (Character.isLetterOrDigit(text.charAt(i))) {
                alphanumeric++;
            }
        }
        return alphanumeric >= minEmbeddedChars;
    }

    static ClaimFormData buildClaimFormData(String rawText, UUID documentId, String documentType) {
        return buildClaimFormData(rawText, SOURCE_OCR, 0.9, documentId, documentType);
    }

    static ClaimFormData buildClaimFormData(String rawText, String textSource, double textConfidence,
                                            UUID documentId, String documentType) {
        ClaimFormData c = new ClaimFormData();
        c.setDocumentId(documentId.toString());
        c.setDocumentType(documentType);
        c.setStatus("QUICK_EXTRACTED");
        c.setProcessedAt(OffsetDateTime.now());

        FieldData rawTextField = new FieldData();
        rawTextField.setValue(rawText);
        rawTextField.setConfidence(textConfidence);
        rawTextField.setNeedsReview(textConfidence < 0.75);
        c.getFields().put("rawText", rawTextField);

        FieldData processedTextField = new FieldData();
        processedTextField.setValue(normalizeText(rawText));
        processedTextField.setConfidence(textConfidence);
        processedTextField.setNeedsReview(textConfidence < 0.75);
        c.getFields().put("processedText", processedTextField);

        return c;
    }

    private static String normalizeText(String rawText) {
        if (rawText == null || rawText.isBlank()) {
            return "";
        }
        return rawText.replace("\r\n", "\n").replace('\r', '\n');
    }

    @Override
    public void destroy() {
        pagePool.shutdownNow();
        activeTesseracts.forEach(LayoutTesseract::close);
        activeTesseracts.clear();
    }

    private record ExtractionResult(String text, String source, double confidence, List<DocumentLayout.Page> pages) {
        ExtractionResult(String text, String source, double confidence) { this(text, source, confidence, List.of()); }
    }
}
