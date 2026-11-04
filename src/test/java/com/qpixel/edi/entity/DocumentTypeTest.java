package com.qpixel.edi.entity;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DocumentTypeTest {

    @Test
    void fromValue_acceptsAnyFreeFormValueAsMiscellaneous() {
        assertEquals(DocumentType.MISCELLANEOUS, DocumentType.fromValue("INVOICE"));
        assertEquals(DocumentType.MISCELLANEOUS, DocumentType.fromValue("Receipt / Letter"));
        assertEquals(DocumentType.MISCELLANEOUS, DocumentType.fromValue("Whatever-Document"));
    }

    @Test
    void fromValue_mapsExplicitMiscellaneous() {
        assertEquals(DocumentType.MISCELLANEOUS, DocumentType.fromValue("MISCELLANEOUS"));
    }

    @Test
    void fromValue_defaultsToMiscellaneousForBlankValue() {
        assertEquals(DocumentType.MISCELLANEOUS, DocumentType.fromValue(""));
        assertEquals(DocumentType.MISCELLANEOUS, DocumentType.fromValue(null));
    }
}
