package com.qpixel.edi.service.impl;

import java.text.Normalizer;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/** Normalization for field parsing only; original OCR text is never rewritten. */
final class BilingualText {
    private static final Map<String, String> LABELS = new LinkedHashMap<>();
    static {
        LABELS.put("आश्रितको नाम", "Dependent's Name");
        LABELS.put("आश्रितको उमेर", "Dependent's Age");
        LABELS.put("सदस्यको नाम", "Member's Name");
        LABELS.put("बीमितको नाम|बिमितको नाम|बीमित|बिमित", "Insured");
        LABELS.put("बीमा लेख नम्बर|बीमालेख नम्बर|पोलिसी नम्बर|पोलिसी नं\\.?", "Policy Number");
        LABELS.put("क्रम संख्या|क्र\\.सं\\.?", "S.N.");
        LABELS.put("बिरामी भएको मिति|रोग लागेको मिति", "Date of Illness");
        LABELS.put("मिति र समय", "Date & Time");
        LABELS.put("दुर्घटना भएको स्थान", "Place of Accident");
        LABELS.put("चोटको विवरण", "Details of Injury");
        LABELS.put("उपचार गर्ने चिकित्सकको नाम", "Name of Attending Doctor");
        LABELS.put("अस्पतालको नाम", "Name of Hospital");
        LABELS.put("चिकित्सकको नाम|डाक्टरको नाम", "Name of Doctor");
        LABELS.put("रोग निदान|निदान", "Diagnosis");
        LABELS.put("कोठा शुल्क|शय्या शुल्क", "Room Charge");
        LABELS.put("नर्सिङ शुल्क", "Nursing Charges");
        LABELS.put("चिकित्सक शुल्क", "Fees of Medical Practitioners");
        LABELS.put("औषधिको खर्च|औषधि खर्च", "Cost of Medicines, Drugs & Injections");
        LABELS.put("कुल दाबी रकम|जम्मा दाबी रकम", "Total Claimed Amount");
        LABELS.put("अन्य खर्च", "Other, if any");
        LABELS.put("पद", "Designation");
        LABELS.put("विभाग", "Department");
        LABELS.put("उमेर", "Age");
        LABELS.put("नाता|सम्बन्ध", "Relation");
        LABELS.put("मिति", "Date");
        LABELS.put("देखि", "From");
        LABELS.put("सम्म", "To");
    }

    static String forParsing(String raw) {
        if (raw == null) return "";
        String text = Normalizer.normalize(raw, Normalizer.Form.NFC);
        StringBuilder digits = new StringBuilder(text.length());
        for (char character : text.toCharArray()) {
            digits.append(character >= '०' && character <= '९'
                    ? (char) ('0' + character - '०') : character);
        }
        text = digits.toString();
        for (var entry : LABELS.entrySet()) {
            // Require a label separator so words inside names and prose stay intact.
            text = Pattern.compile("(?<![\\p{L}\\p{M}])(?:" + entry.getKey()
                    + ")(?=[ \\t]*[:#-])").matcher(text).replaceAll(entry.getValue());
        }
        return text;
    }
}
