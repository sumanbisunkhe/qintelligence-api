package com.qpixel.edi.service.impl;

import com.qpixel.edi.dto.DocumentLayout;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PageCategoryClassifierTest {
    private DocumentLayout.Line line(String text, double y, double confidence) {
        return new DocumentLayout.Line(text, .2, y, .5, .02, confidence);
    }
    private DocumentLayout.Page page(DocumentLayout.Line... lines) {
        return new DocumentLayout.Page(1, 1000, 1400, "OCR", List.of(lines));
    }
    @Test void classifiesSeparateAttachmentHeadings() {
        assertEquals("SURVEY_FEE", PageCategoryClassifier.classify(page(line("SURVEY FEE", .12, .95))).category().code());
        assertEquals("TAX_INVOICE", PageCategoryClassifier.classify(page(line("Tax   Invoice", .08, .88))).category().code());
        assertEquals("TAX_INVOICE", PageCategoryClassifier.classify(page(line("TAX INVOICE oS", .08, .88))).category().code());
        assertEquals("TAX_INVOICE", PageCategoryClassifier.classify(page(line("कर बीजक", .2, .9))).category().code());
    }
    @Test void doesNotClassifyBodyReferencesOrContinuePreviousPage() {
        assertEquals("UNCLASSIFIED", PageCategoryClassifier.classify(page(line("TAX INVOICE", .6, .99))).category().code());
        assertEquals("UNCLASSIFIED", PageCategoryClassifier.classify(page(line("Please pay the survey fee", .2, .99))).category().code());
        assertEquals("UNCLASSIFIED", PageCategoryClassifier.classify(page()).category().code());
    }
    @Test void preservesEvidenceAndFlagsUncertainOrConflictingHeadings() {
        var category = PageCategoryClassifier.classify(page(line("SURVEY FEE", .12, .45))).category();
        assertTrue(category.needsReview()); assertEquals("SURVEY FEE", category.heading());
        assertEquals(.45, category.confidence());
        assertEquals("UNCLASSIFIED", PageCategoryClassifier.classify(page(line("SURVEY FEE", .1, .9), line("TAX INVOICE", .2, .9))).category().code());
    }

    @Test void recognizesEmbeddedSubjectAndShiftedHeadings() {
        assertEquals("ESTIMATE", PageCategoryClassifier.classify(page(line("QUOTATION TEL: 01-0000000", .42, .9))).category().code());
        assertEquals("SURVEY_REPORT", PageCategoryClassifier.classify(page(line("MOTOR ACCIDENT LOSS SURVEY REPORT", .2, .9))).category().code());
        assertEquals("CLAIM_FORM", PageCategoryClassifier.classify(page(line("मोटर दावी फारम", .2, .9))).category().code());
    }
    @Test void usesIndependentFieldGroupsAndDoesNotConfuseReferences() {
        assertEquals("EMAIL", PageCategoryClassifier.classify(page(line("From: sender@example.test", .1, .9),
                line("To: recipient@example.test", .2, .9))).category().code());
        assertEquals("REGISTRATION", PageCategoryClassifier.classify(page(line("सवारीधनीको फोटो", .1, .9),
                line("नामसारी भएको", .4, .9), line("हस्ताक्षर", .5, .9))).category().code());
        assertEquals("UNCLASSIFIED", PageCategoryClassifier.classify(page(line("The survey mentions police report and driving license no", .5, .9))).category().code());
    }
    @Test void onlyContinuesWithSupportingEvidenceAndMarksItForReview() {
        var pages = PageCategoryClassifier.classifyPages(List.of(
                page(line("MOTOR ACCIDENT LOSS SURVEY REPORT", .1, .9)),
                new DocumentLayout.Page(2, 1000, 1400, "OCR", List.of(line("13. Extent of damages", .1, .9), line("14. Estimate of Loss", .2, .9))),
                new DocumentLayout.Page(3, 1000, 1400, "OCR", List.of(line("An unrelated letter", .1, .9)))));
        assertEquals("SURVEY_REPORT", pages.get(1).category().code());
        assertTrue(pages.get(1).category().needsReview());
        assertEquals("UNCLASSIFIED", pages.get(2).category().code());
    }
    @Test void recognizesNepaliAndSplitLicenceHeadings() {
        assertEquals("DRIVING_LICENSE", PageCategoryClassifier.classify(page(
                line("सवारी चालक अनुमति पत्र", .1, .9))).category().code());
        assertEquals("DRIVING_LICENSE", PageCategoryClassifier.classify(page(
                line("सवारी चालक अनुमतिपत्र", .1, .9))).category().code());
        var category = PageCategoryClassifier.classify(page(
                line("DR1V1NG", .65, .8), line("L1CENCE", .68, .8),
                line("D.L.No: 01-12345", .72, .9))).category();
        assertEquals("DRIVING_LICENSE", category.code());
        assertTrue(category.needsReview());
        assertEquals("DRIVING_LICENSE", PageCategoryClassifier.classify(page(
                line("DRIVING LICENSE", .7, .9), line("DL No: 12345", .75, .9))).category().code());
    }
    @Test void recognizesNoisyLicenceCardOcr() {
        var noisyCard = page(
                line("SN GOVERNMENT OF NEPAL bd", .1, .85),
                line("BTC DRIVING LICENSE | PERERE", .15, .88),
                line("4816: prabin.", .22, .75),
                line("Address: jajarkot-", .26, .8),
                line("F/H Name: [Pui 0) | 5 )", .30, .8),
                line("citizenship 10: ६२ 09-60-0593 धर, ॥ डी", .34, .82),
                line("“0.0... 09-0%-30Rassport No w it दै :", .38, .7)
        );
        assertEquals("DRIVING_LICENSE", PageCategoryClassifier.classify(noisyCard).category().code());
    }
    @Test void recognizesNoisyLicenceCardShiftedLowViaSignature() {
        var noisyCardLow = page(
                line("SN GOVERNMENT OF NEPAL bd", .60, .85),
                line("BTC DRIVING LICENSE | PERERE", .65, .88),
                line("Address: jajarkot-", .70, .8),
                line("F/H Name: [Pui 0) | 5 )", .74, .8),
                line("citizenship 10: ६२ 09-60-0593 धर, ॥ डी", .78, .82)
        );
        assertEquals("DRIVING_LICENSE", PageCategoryClassifier.classify(noisyCardLow).category().code());
    }
    @Test void recognizesNoisyTaxInvoiceViaSignature() {
        var noisyInvoice = page(
                line("Balaju-16, Kathmandu", .60, .8),
                line("TAX INVOICE oS", .63, .85),
                line("Vat Regd. No: 6 0 0 2 5 0 6 7 8", .68, .9),
                line("InvoiceNo. 303", .72, .9),
                line("Sub Amount", .76, .85),
                line("Taxable Amount", .80, .9),
                line("13%VAT 2829 «67 ..", .85, .88),
                line("Grand Total", .90, .9)
        );
        assertEquals("TAX_INVOICE", PageCategoryClassifier.classify(noisyInvoice).category().code());
    }
    @Test void retainsDigitalLicenceDetailsWhenOcrMissesTheCard() {
        var embedded = page(line("DRIVING LICENSE CARD", .1, 1),
                line("DL No: 01-12345", .2, 1), line("Category: A, B", .3, 1),
                line("Name: Example Driver", .4, 1));
        var merged = QuickExtractionServiceImpl.retainDigitalLicence(embedded,
                page(line("DRIVING LICENSE CARD", .1, .8), line("Office stamp", .8, .8)));
        assertEquals("DRIVING_LICENSE", PageCategoryClassifier.classify(merged).category().code());
        assertEquals(5, merged.lines().size());
        assertTrue(merged.lines().stream().anyMatch(l -> l.text().equals("Category: A, B")));
        assertTrue(merged.lines().stream().anyMatch(l -> l.text().equals("Name: Example Driver")));
        assertTrue(merged.lines().stream().anyMatch(l -> l.text().equals("Office stamp")));
    }

    @Test void rejectsLicenceReferencesWithoutHeading() {
        assertEquals("UNCLASSIFIED", PageCategoryClassifier.classify(page(
                line("Please attach driving license", .7, .9),
                line("DL No: 12345", .75, .9))).category().code());
        assertEquals("UNCLASSIFIED", PageCategoryClassifier.classify(page(
                line("Date of Birth: 2001", .1, .9), line("B.G: A+", .2, .9))).category().code());
    }
    @Test void evaluateSuppliedSampleWithoutCommittingPrivateOcr() throws Exception {
        String fixture = System.getenv("PAGE_CATEGORY_SAMPLE_JSON");
        org.junit.jupiter.api.Assumptions.assumeTrue(fixture != null);
        var mapper = new tools.jackson.databind.ObjectMapper();
        var root = mapper.readTree(java.nio.file.Files.readString(java.nio.file.Path.of(fixture)));
        var layout = mapper.treeToValue(root.path("fields").path("layout").path("value"), DocumentLayout.class);
        var classified = PageCategoryClassifier.classifyPages(layout.pages());
        java.nio.file.Files.writeString(java.nio.file.Path.of("/private/tmp/page-category-evaluation.json"), mapper.writerWithDefaultPrettyPrinter().writeValueAsString(classified.stream()
                .map(p -> java.util.Map.of("page", p.page(), "category", p.category())).toList()));
        assertEquals("SURVEY_FEE", classified.get(0).category().code());
        assertEquals("TAX_INVOICE", classified.get(1).category().code());
        assertEquals("DRIVING_LICENSE", classified.get(9).category().code());
        assertEquals("SURVEY_REPORT", classified.get(35).category().code());
    }
}
