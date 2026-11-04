package com.qpixel.edi.service.impl;

import com.qpixel.edi.dto.DocumentLayout;
import java.text.Normalizer;
import java.util.List;
import java.util.ArrayList;
import java.util.Locale;
import java.util.regex.Pattern;

/** Classifies each page independently using title evidence near its top, never body references. */
public final class PageCategoryClassifier {
    private record Rule(String code, String label, Pattern pattern) {}
    private static Rule rule(String code, String label, String titles) {
        return new Rule(code, label, Pattern.compile("^(?:" + titles + ")$"));
    }
    private static final List<Rule> RULES = List.of(
        rule("SURVEY_FEE", "Survey Fee", "(?:FINAL )?SURVEY(?:OR)? FEE(?: BILL| INVOICE)?|सर्भे शुल्क"),
        rule("TAX_INVOICE", "Tax Invoice", "(?:VAT )?TAX INVOICE(?: [A-Z0-9]{1,4})?|कर बि[जब]क|कर बी[जब]क"),
        rule("INVOICE", "Invoice", "(?:COMMERCIAL |PROFORMA |SALES )?INVOICE|BILL|बिजक|बीजक"),
        rule("RECEIPT", "Receipt", "(?:PAYMENT |CASH |OFFICIAL )?RECEIPT|भर्पाई|रसिद"),
        rule("SURVEY_REPORT", "Survey Report", "(?:(?:FINAL|PRELIMINARY|INTERIM) )?(?:MOTOR ACCIDENT LOSS )?SURVEY(?:OR)? REPORT"),
        rule("CLAIM_FORM", "Claim Form", "(?:(?:MOTOR|MEDICAL|HEALTH|INSURANCE|ACCIDENT) )?CLAIM FORM|(?:मोटर )?दा[बव][ीि] फार[माम]+"),
        rule("POLICY", "Insurance Policy", "(?:MOTOR |HEALTH |LIFE )?(?:INSURANCE POLICY|POLICY SCHEDULE)|बीमालेख"),
        rule("ESTIMATE", "Repair Estimate", "(?:REPAIR |COST |SERVICE )?ESTIMATE|QUOTATION"),
        rule("POLICE_REPORT", "Police Report", "POLICE REPORT|ACCIDENT REPORT|प्रहरी प्रतिवेदन"),
        rule("DISCHARGE_SUMMARY", "Discharge Summary", "DISCHARGE SUMMARY|DISCHARGE REPORT"),
        rule("MEDICAL_REPORT", "Medical Report", "MEDICAL REPORT|LABORATORY REPORT|LAB REPORT|DIAGNOSTIC REPORT"),
        rule("DRIVING_LICENSE", "Driving License", "(?:[A-Z0-9]{1,4} )?DRIVING LICEN[CS]E(?: CARD)?(?: [A-Z0-9]{1,6})?|सवारी चालक अनुमति\\s*पत्र"),
        rule("CLAIM_SUMMARY", "Claim Summary", "(?:MOTOR )?CLAIM DETAILS(?: PRINT DATE.*)?"),
        rule("REGISTRATION", "Vehicle Registration", "VEHICLE REGISTRATION(?: CERTIFICATE)?|सवारी दर्ता प्रमाण पत्र(?: नवीकरण.*)?")
    );

    private record Signature(String code, String label, List<Pattern> groups) {}
    private static Signature signature(String code, String label, String... groups) {
        return new Signature(code, label, java.util.Arrays.stream(groups).map(Pattern::compile).toList());
    }
    // Each group is independent evidence; matching several variants of one field counts once.
    private static final List<Signature> SIGNATURES = List.of(
        signature("TAX_INVOICE", "Tax Invoice", "TAX\\s+INVOICE|कर\\s*बि[जब]क|कर\\s*बी[जब]क|भ्याट\\s*बिजक", "VAT\\s*(?:REG|REGD|NO|NUMBER)|PAN\\b|भ्याट|प्यान|INVOICE\\s*NO|बिजक\\s*नं", "13\\s*%\\s*VAT|TAXABLE\\s*AMOUNT|NON\\s*TAXABLE|GRAND\\s*TOTAL|करयोग्य|जम्मा\\s*रकम|SUB\\s*AMOUNT"),
        signature("DRIVING_LICENSE", "Driving License", "DR[I1]V[I1]NG\\s+L[I1]CEN[CS]E(?: CARD)?|सवारी\\s+चालक\\s+अनुमति", "\\bD\\s*L\\s*(?:NO|NUMBER)\\b|\\bL[I1]CEN[CS]E\\s*(?:NO|NUMBER)\\b|अनुमति\\s*पत्र\\s*(?:नं|नम्बर)|CITIZENSHIP|नागरिकता|F\\s*/?\\s*H\\s*NAME", "DATE OF BIRTH|D\\s*O\\s*B|EXPIRY DATE|VALID UNTIL|B\\s*G|GOVERNMENT OF NEPAL|नेपाल सरकार|PASSPORT|राहदानी"),
        signature("REGISTRATION", "Vehicle Registration", "सवारीधनी|सवारी धनी|सवारी दर्ता|सवारीको मोडेल|प्रमाण पत्र", "नामसारी|नवीकरण|सिलिण्डर|इन्जिन", "सवारीको किसिम|हर्ष पावर|हस्ताक्षर|च्यासिस|अधिकृतको सही"),
        signature("POLICY", "Insurance Policy", "(?:बीमा|वीमा|दीमा)लेखको तालिका", "बीमा अवधि|बीमाशुल्क|बीमा प्रस्ताव", "रक्षावरण|जोखिम|बीमित"),
        signature("POLICE_REPORT", "Police Report", "ट्राफिक प्रहरी|प्रहरी कार्यालय|प्रहरी कर्मचारी", "सवारी दुर्घटना प्रमाणित|दुर्घटनास्थल", "घाईते|घाइते|चालकको विवरण|दुर्घटना मिति"),
        signature("CLAIM_FORM", "Claim Form", "दावी फाराम|दाबी फाराम|दावी फारम|दाबी फारम", "बीमित|बीमालेख", "दुर्घटना|क्षति"),
        signature("SETTLEMENT_VOUCHER", "Settlement Voucher", "BANK DETAILS", "दायित्वबाट|दावी फछ|दाबी फछ", "राजीखूशी|मन्जुर|मन्जा"),
        signature("CLAIM_SUMMARY", "Claim Summary", "LOSS COMPUTATION|TOTAL LOSS NET PAYABLE", "REPAIR BASIS|REPAIR BASISTOTAL", "SURVEYOR INFORMATION|SURVEY FEE|TOTAL AMOUNT"),
        signature("EMAIL", "Email Correspondence", "(?:^|\\n)(?:WV )?FROM ", "(?:^|\\n)(?:WV )?(?:TO|DATE|SENT) ", "@"),
        signature("ESTIMATE", "Repair Estimate", "PARTS DESCRIPTION|PART NO", "QTY|QUANTITY", "RATE|ROTE", "SERVICE CENTER|AUTO WORKSHOP|QUOTATION"),
        signature("SURVEY_REPORT", "Survey Report", "SUMMARY OF ASSESSMENT|PARTICULARS OF (?:INSURED DRIVER|TP VEHICLE)|EXTENT OF DAMAGES|[0-9]+ DEPRECIATION", "SALVAGE VALUE|ESTIMATE OF LOSS|RISK COVERAGE|[0-9]+ OBSERVATION", "TOTAL ASSESSMENT|SURVEY|AVERAGE CLAUSE|CAUSE OF LATE SUBMISSION"),
        signature("SURVEYOR_APPOINTMENT", "Surveyor Appointment", "SUBJECT ABOUT SURVEYOR APPOINTMENT", "CLAIM NO|POLICY NO", "DEPUTED|CONDUCT THE SURVEY"),
        signature("ACCIDENT_NOTICE", "Accident Notice", "(?:बिषय|विषय) दुर्घटना जानकारी सम्बन्धमा", "बीमा|बिमा", "दुर्घटना")
    );

    private static String normalize(String text) {
        return Normalizer.normalize(text == null ? "" : text, Normalizer.Form.NFKC).toUpperCase(Locale.ROOT)
                .replaceAll("[\\p{P}&&[^@]]+", " ").replaceAll("[\\t ]+", " ").strip();
    }

    private static DocumentLayout.Page withCategory(DocumentLayout.Page page, DocumentLayout.PageCategory category) {
        return new DocumentLayout.Page(page.page(), page.width(), page.height(), page.source(), page.lines(),
                page.blocks(), page.tables(), page.readingOrderMethod(), category);
    }

    /** A continuation must have its own matching fields; adjacency alone is never evidence. */
    public static List<DocumentLayout.Page> classifyPages(List<DocumentLayout.Page> pages) {
        var result = new ArrayList<DocumentLayout.Page>();
        for (var page : pages) {
            var classified = classify(page);
            if (classified.category().code().equals("UNCLASSIFIED") && !result.isEmpty()) {
                var previous = result.get(result.size() - 1);
                if (page.page() == previous.page() + 1 && previous.category().confidence() >= .65) {
                    String text = page.lines().stream().map(l -> normalize(l.text())).collect(java.util.stream.Collectors.joining("\n"));
                    if (previous.category().code().equals("CLAIM_FORM") && (
                            text.contains("दुर्घटना") && text.contains("विवरण दिनुहोस्")
                            || text.contains("नक्सा") && text.contains("बीमितको हस्ताक्षर"))) {
                        classified = withCategory(page, new DocumentLayout.PageCategory("CLAIM_FORM", "Claim Form", .65,
                                "Continuation cues: accident description or sketch; claimant declaration", true));
                    }
                    for (var signature : SIGNATURES) {
                        if (!signature.code().equals(previous.category().code())) continue;
                        var hits = signature.groups().stream().map(p -> p.matcher(text)).filter(java.util.regex.Matcher::find).map(java.util.regex.Matcher::group).toList();
                        if (hits.size() >= 2) classified = withCategory(page, new DocumentLayout.PageCategory(signature.code(), signature.label(), .6,
                                "Continuation cues: " + String.join("; ", hits), true));
                    }
                }
            }
            result.add(classified);
        }
        return List.copyOf(result);
    }

    public static DocumentLayout.Page classify(DocumentLayout.Page page) {
        DocumentLayout.PageCategory category = new DocumentLayout.PageCategory("UNCLASSIFIED", "Unclassified", 0, "", true);
        double best = -1;
        boolean conflicting = false;
        double firstText = page.lines().stream().filter(l -> l.text() != null && l.text().length() >= 5)
                .mapToDouble(DocumentLayout.Line::y).min().orElse(0);
        double headerLimit = Math.min(.55, Math.max(.35, firstText + .28));
        for (var line : page.lines()) {
            if (line.y() > headerLimit || line.text() == null || line.text().length() > 100) continue;
            String title = normalize(line.text()).replaceAll("\\s+", " ")
                    .replaceFirst("^(?:SUBJECT|SUB|विषय|बिषय)\\s+", "")
                    .replaceFirst("\\s+(?:TEL|TRANSACTION DATE|PRINT DATE)\\s+.*$", "");
            for (var rule : RULES) {
                if (!rule.pattern().matcher(title).matches()) continue;
                double confidence = Math.max(0, Math.min(1, line.confidence()));
                if (best >= 0 && !category.code().equals(rule.code())) conflicting = true;
                if (confidence > best) {
                    best = confidence;
                    category = new DocumentLayout.PageCategory(rule.code(), rule.label(), confidence, line.text(), confidence < .65);
                }
            }
        }
        if (conflicting) category = new DocumentLayout.PageCategory("UNCLASSIFIED", "Unclassified", 0, "Conflicting page headings", true);
        if (best < 0 && !conflicting) {
            String text = page.lines().stream().map(l -> normalize(l.text())).collect(java.util.stream.Collectors.joining("\n"));
            var candidates = new ArrayList<DocumentLayout.PageCategory>();
            for (var signature : SIGNATURES) {
                var hits = signature.groups().stream().map(p -> p.matcher(text)).filter(java.util.regex.Matcher::find).map(java.util.regex.Matcher::group).toList();
                // A licence title plus its number is sufficient even on a card placed
                // low on a scanned sheet. Keep the title anchored to avoid body references.
                boolean licenceEvidence = signature.code().equals("DRIVING_LICENSE")
                        && Pattern.compile("(?m)^(?:[0-9 ]+ )?(?:DR[I1]V[I1]NG\\s+L[I1]CEN[CS]E(?: CARD)?|सवारी\\s+चालक\\s+अनुमति(?:\\s*पत्र)?)$").matcher(text).find()
                        && signature.groups().get(1).matcher(text).find();
                if (hits.size() < 3 && !licenceEvidence) continue;
                candidates.add(new DocumentLayout.PageCategory(signature.code(), signature.label(), .7,
                        "Field cues: " + String.join("; ", hits), true));
            }
            if (candidates.size() == 1) category = candidates.get(0);
        }
        return withCategory(page, category);
    }
}
