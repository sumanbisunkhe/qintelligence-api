# Page classification for claim attachments

Each scanned sheet is classified independently. A single PDF may contain several attachment types. The classifier runs after OCR and layout analysis; existing extractions are classified on read without altering reviewed text.

## Evidence used

1. Normalize Unicode, capitalization, punctuation and whitespace while preserving email markers.
2. Search short titles in the upper content region, adapting to the first recognized text for small attachments placed lower on a sheet. Never use a title found deep in the page as standalone evidence.
3. Recognize English and Nepali title variants, including Survey Fee, Tax Invoice, Motor Accident Loss Survey Report, driving licenses and motor claim forms.
4. When there is no reliable title, require at least three independent groups of distinctive fields. Repeated matches of one field count once. Examples: email sender, recipient/date and an email address; policy schedule, premium/period and insured/risk fields; assessment summary, salvage and assessment totals.
5. A contiguous continuation may use the previous page only with at least two matching field groups on the current page, or distinctive claim-form questions/declarations. It never inherits a category solely from adjacency. Weak continuation labels cannot recursively propagate.
6. Conflicting title evidence or competing field signatures result in Unclassified. Missing OCR is not proof of a photograph page.

Category output includes code, label, matched heading or field cues, confidence and review flag. Field-based labels require review. Field/continuation confidence is a conservative rule score, not a calibrated probability.

## Sample review

The supplied 42-page claim sample was visually reviewed in full and compared with its existing OCR. Current rules recognize 33 pages:

| Pages | Category |
| --- | --- |
| 1 | Survey Fee |
| 2–3 | Tax Invoice |
| 7–8, 11–12 | Vehicle Registration |
| 9, 31, 33 | Repair Estimate |
| 10 | Driving License |
| 14–16 | Claim Form |
| 17–18 | Police Report |
| 20, 23 | Settlement Voucher |
| 21–22 | Claim Summary |
| 24–26 | Email Correspondence |
| 29 | Accident Notice |
| 30 | Insurance Policy |
| 35 | Surveyor Appointment |
| 36–42 | Survey Report |

Pages 4–6, 13, 19, 27–28, 32 and 34 stay unclassified. Visual review shows that these include a license, registration/permit material, handwriting, a policy attachment, a repair sheet and photographs. Their existing OCR does not support reliable automatic labels. Improving OCR or adding a separately validated visual classifier is required for these pages; no sample-specific page-number rules were added.

Tests cover negative body references, independent fields, bilingual titles, shifted headings, conflicts and evidence-supported continuation. An optional `PAGE_CATEGORY_SAMPLE_JSON` environment variable runs the 42-page sample evaluation without committing private scanned text or images.
