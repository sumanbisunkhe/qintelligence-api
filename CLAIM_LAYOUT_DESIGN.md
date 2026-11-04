# Extracting variable claim bundles

A claim bundle is a sequence of evidence pages, not one fixed form. The supplied 42-page sample contains printed English reports, Nepali forms, invoices, handwritten cards, stamps, tables, and photographs. Processing must not assume that an invoice, license or report occupies a particular page or rectangle.

## Implemented pipeline

1. **Retain the source.** Keep the original PDF and physical page order. Render original pages on demand for the viewer; display one page at a time. No font reconstruction is needed to preserve appearance.
2. **Choose extraction per page.** Use embedded text and glyph positions on genuine digital pages. OCR image-dominant scans, even when their PDF carries a stale OCR layer. Each page is routed independently.
3. **Correct conservatively.** Use grayscale, bounded contrast correction and small-angle deskew. Detect orientation separately; rotate only when orientation confidence meets `EXTRACTION_ORIENTATION_MIN_CONFIDENCE` (default 12). Weak guesses on handwritten/stamp-heavy pages must not rotate the document automatically.
4. **Recognize once.** Request both UTF-8 text and TSV hierarchy from the same native recognition pass. Preserve each word's position, confidence, block, paragraph and line membership. Build tight line boxes from actual word boxes, excluding table borders from font size estimates.
5. **Map coordinates back.** Reverse preprocessing rotation and scaling. Store normalized top-left coordinates against the original page. The same transform applies to words, lines and table cells.
6. **Infer structure.** Preserve native text-block grouping. Detect printed table grids from intersecting page rules and associate words with cells. Grid cells are candidates, not guaranteed merged-cell interpretation. Pages without reliable grid evidence remain text blocks; unruled tables are not guessed into authoritative cells.
7. **Resolve reading order.** Apply recursive whitespace cuts to separate columns and document panels, accommodating spanning headings and footers. Read table candidates in row order. Do not globally sort every line by Y: that interleaves independent columns.
8. **Keep uncertainty visible.** Preserve all OCR words in JSON. The viewer hides uncertain words below confidence 0.5 by default and substitutes `[unclear]` in readable text. Users can show them explicitly. Blocks containing uncertain recognition and table candidates require review; the processing status honors these flags even when average OCR confidence is high.
9. **Separate presentation from evidence.** Show the original scan with optional word highlights and selectable block locations. Display recognized text separately using natural font sizing; never stretch or squeeze an OCR sentence to imitate its bounding rectangle.

The structured output remains independent of any field parser. Such parsing is optional downstream logic and does not determine page segmentation, layout or reading order.

## Output contract

`fields.layout.value` contains `coordinateSystem: normalized-top-left` and pages:

- `page`, `width`, `height`, `source`: identity and original-page aspect ratio.
- `lines`: recognized text, tight box, aggregate confidence, native `blockId`, and `words` with individual boxes and confidence.
- `blocks`: text/table type, bounds, zero-based `readingOrder`, text, `lineIndices`, confidence and `needsReview`.
- `tables`: detected grid candidates with bounds, cells, row/column indices and review status.
- `readingOrderMethod`: `recursive-whitespace-cuts`.

`rawText` retains the engine's output. `layoutText` follows inferred block reading order. Searchable PDFs preserve the original visible page content; OCR accuracy and layout inference are not guaranteed by that visual preservation.

Older extractions without `words`/`blocks` still open in the viewer. They use existing line boxes and need a new extraction for the richer representation. Optional fixed-layout profiles remain available only when explicitly configured; the generic default needs no profile and does not depend on page numbers. Disable `EXTRACTION_REGIONS_FILE` for mixed/variable claim bundles.

## Verification and limits

Unit checks cover shuffled two-column lines, spanning headings/footers, changed page sequences, table detection from actual ruled images, word confidence retention and malformed geometry. The private real-world sample is exercised through an opt-in acceptance test; it is not committed to the repository:

```sh
CLAIM_SAMPLE_PDF='/absolute/path/to/claim sample.pdf' \
CLAIM_LAYOUT_OUTPUT=/private/tmp/claim-layout.json \
./gradlew test --tests '*ClaimSampleLayoutTest'
```

Structural acceptance confirms page coverage, original order, finite normalized coordinates and output presence. It does not establish transcription accuracy without manually checked text and table annotations.

Tesseract remains limited on handwriting, seals, degraded copies, photographs and merged/unruled tables. These cases retain the source image and uncertain output for review. A handwriting-capable recognition provider can later replace the local OCR adapter while keeping the same page/word/block contract; no claim documents are uploaded to an external service by this implementation. Reading order is geometric inference and may need review for complex nested layouts.
