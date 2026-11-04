package com.qpixel.edi.service.impl;

import com.qpixel.edi.entity.DocumentType;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DocumentTypeExtractorTest {
    @Test
    void keepsUnknownAndUnrelatedDocumentsMiscellaneous() {
        assertEquals(DocumentType.MISCELLANEOUS, DocumentTypeExtractor.extract(null));
        assertEquals(DocumentType.MISCELLANEOUS, DocumentTypeExtractor.extract(" \n "));
        assertEquals(DocumentType.MISCELLANEOUS, DocumentTypeExtractor.extract("MEDICAL CLAIM FORM"));
        assertEquals(DocumentType.MISCELLANEOUS, DocumentTypeExtractor.extract(
                "INVOICE\n" + "Item details\n".repeat(10) + "Medical claim form attached"));
    }

    @Test
    void classifiesDrivingLicenseFromTitleAndSupportingEvidence() {
        assertEquals(DocumentType.DRIVING_LICENSE, DocumentTypeExtractor.extract("""
                GOVERNMENT OF NEPAL
                DRIVING LICENSE
                D.L. No: 02-92-59019301
                Category: A
                """));
        assertEquals(DocumentType.DRIVING_LICENSE, DocumentTypeExtractor.extract("""
                नेपाल सरकार
                सवारी चालक अनुमति पत्र
                वर्ग A
                """));
        assertEquals(DocumentType.DRIVING_LICENSE, DocumentTypeExtractor.extract("""
                SN GOVERNMENT OF NEPAL bd
                Sree ETRE Er 8 क
                BTC DRIVING LICENSE | PERERE
                Address: jajarkot-
                F/H Name: [Pui 0) | 5 )
                citizenship 10: ६२ 09-60-0593
                """));
    }

    @Test
    void doesNotClassifyABodyMentionAsDrivingLicense() {
        assertEquals(DocumentType.MISCELLANEOUS, DocumentTypeExtractor.extract(
                "Please attach the driving license number to the claim."));
    }
}
