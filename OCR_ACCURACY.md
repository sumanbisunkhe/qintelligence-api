# Nepali and English extraction

The backend prefers the project’s pinned official `tessdata_best` models when installed. Explicit `TESSDATA_PREFIX` still takes precedence. Models remain outside Git; rerun this installer on another machine:

```sh
python3 scripts/install_ocr_models.py
```

The installer downloads `nep`, `eng`, and `osd` from an immutable official revision and records SHA-256 hashes in `ocr-models/tessdata_best/manifest.json`. HTTPS certificate verification stays enabled.

Restart the backend after changing OCR settings. Defaults:

| Environment variable | Default | Purpose |
| --- | --- | --- |
| `TESSERACT_LANGUAGE` | `nep+eng` | Language order; compare against `eng+nep` on checked pages |
| `TESSDATA_PREFIX` | empty | Explicit directory override; otherwise prefer installed project models |
| `EXTRACTION_OCR_DPI` | `300` | PDF rendering resolution; test 400 for small print |
| `EXTRACTION_PAGE_SEG_MODE` | `1` | Automatic layout and orientation, using the orientation model |
| `EXTRACTION_THRESHOLDING_METHOD` | `2` | Sauvola adaptive thresholding in Tesseract 5 |
| `EXTRACTION_DESKEW` | `true` | Conservative correction of tilt up to 5 degrees |
| `EXTRACTION_CONTRAST` | `true` | Gentle contrast stretch for faded scans |
| `EXTRACTION_REGIONS_FILE` | empty | Optional fixed-layout crop profile |

Preprocessing composites transparent backgrounds onto white, retains grayscale, and avoids erosion or deleting small components that could be Nepali vowel marks. Small scans are enlarged; this cannot recover missing source detail. Page orientation correction is performed by Tesseract; slight tilt is corrected beforehand. If a custom model directory lacks `osd.traineddata`, page mode 1 falls back to mode 3.

The bilingual text parsing layer recognizes common Nepali labels with separators and normalizes Nepali digits in its parsing copy. Raw and processed OCR text preserve original digits and script. Dates are not converted between Bikram Sambat and Gregorian calendars. Unknown labels still require review or additional aliases.

## Fixed form regions

Without a profile, full-page OCR is used. For a fixed layout, supply an ordered JSON array of crops. Coordinates are fractions of the original page, before deskew; pages start at 1. **On configured pages only these crops are OCRed**, so include the title and every relevant section. Each crop should contain its label and value so the field parser can identify it. Do not apply one form's crop profile to unrelated layouts.

```json
[
  {"page":1,"name":"title","x":0.1,"y":0.04,"width":0.8,"height":0.1,"psm":6},
  {"page":1,"name":"memberName","x":0.1,"y":0.24,"width":0.8,"height":0.05,"psm":7}
]
```

These coordinates illustrate the format; adjust them against the actual form. Supported crop modes: 6 (block), 7 (line), 8 (word), 11 (sparse), 13 (raw line). Unconfigured pages continue full-page OCR. Page numbering restarts for each uploaded chunk.

## Measure accuracy before choosing settings

Create manually checked UTF-8 transcripts for 10–20 representative page images, including small print and both scripts. Put image and transcript paths in a manifest relative to the manifest directory:

```json
[{"image":"pages/sample.png","truth":"truth/sample.txt"}]
```

```sh
python3 scripts/benchmark_ocr.py checked-pages.json --output ocr-benchmark.json
```

This compares `nep+eng` and `eng+nep`, with modes 1, 3 and 6, using the best models and adaptive thresholding. Output reports character error rate (CER), word error rate (WER), Nepali CER, English CER, and runtime for each configuration. Lower error rates are better; absent scripts are reported as null. English/Nepali CER measures each script's filtered character sequence and excludes digits; total CER includes numbers and punctuation. These are CLI recognition comparisons, not an end-to-end backend benchmark of preprocessing or field extraction. Check names, dates and amounts against verified values separately. Do not choose settings using confidence alone or claim improvement without ground truth.

For an opt-in native backend smoke check using a private PDF fixture:

```sh
OCR_SMOKE_PDF=/absolute/path/to/bilingual.pdf OCR_SMOKE_PAGE=2 ./gradlew test --tests '*BilingualOcrSmokeTest'
```

Keep model accuracy and runtime tradeoffs visible: best models are slower, and deskew/contrast may need to be disabled for unusual layouts after comparison with verified transcripts.

Sources: [Tesseract image-quality guidance](https://tesseract-ocr.github.io/tessdoc/ImproveQuality.html), [official best models](https://github.com/tesseract-ocr/tessdata_best), [language order](https://tesseract-ocr.github.io/tessdoc/Command-Line-Usage.html).

## Preserve spacing and scanned appearance

New extractions include `fields.layout` (page dimensions and normalized line boxes) and `fields.layoutText` (estimated indentation, column spacing, blank lines and page breaks). `processedText` now preserves the OCR's whitespace instead of collapsing it. Plain text cannot reproduce proportional fonts, merged table cells or handwritten marks exactly.

The document viewer provides **Searchable PDF**, **Download text**, **Layout data**, and a **Page layout** tab. Original uploads are kept unchanged. Searchable PDFs retain the original PDF pages, images, drawings, visible text, colors and marks and add an invisible Unicode text layer. Existing invisible OCR text in top-level page content is replaced to avoid duplicate search results; invisible text inside nested form objects is retained. Image uploads are embedded losslessly. Searchable exports are stored beside the extracted JSON and are removed when a document is deleted. Editing reviewed field values does not change the OCR text layer.

The PDF exporter uses an installed Unicode TrueType font supporting both Nepali and English. On this Mac, Arial Unicode is detected automatically. On other machines, set `OCR_PDF_FONT` to a suitable `.ttf` file. If the font is unavailable or lacks a required glyph, extraction and the original file remain available, while the searchable export is omitted and the reason is logged.

Endpoints:

- `GET /api/v1/documents/{id}/searchable` — searchable PDF (409 when unavailable)
- `GET /api/v1/documents/{id}/text` — UTF-8 text with estimated spacing
- `GET /api/v1/documents/{id}/layout` — positioned JSON (409 for older extractions without layout)

Restart the backend to load this change. Previously extracted documents need a new extraction to obtain layout data and searchable PDFs; originals and reviewed JSON are not automatically rewritten. The exporter preserves visible page content, but rewriting a signed PDF does not preserve its cryptographic signature; the original signed upload is retained.

## Variable claim bundles

The page layout viewer now uses the original page image with optional word highlights and readable blocks, rather than rebuilding fonts from large line rectangles. Extraction emits word-level confidence, adaptive block order and ruled-table candidates. No fixed template or page sequence is needed. Orientation guesses below confidence 12 are ignored, and uncertain blocks trigger review. See [claim layout design](CLAIM_LAYOUT_DESIGN.md) for the output contract, verification and limitations.
