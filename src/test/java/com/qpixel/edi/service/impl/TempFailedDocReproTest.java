package com.qpixel.edi.service.impl;

import com.qpixel.edi.entity.DocumentType;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.UUID;

/** Temporary reproduction of the FAILED document processing. */
class TempFailedDocReproTest {

    @Test
    void reproduceFailedProcessing() throws Exception {
        Path pdf = Path.of("/Users/sumanbisunkhe/Projects/Qpxiel/edi/edi/storage/documents/2026/09/776ec964-db03-4f3f-9c97-47fc9c10e01c.pdf");
        QuickExtractionServiceImpl service = new QuickExtractionServiceImpl("", "nep+eng", 300, 20);
        try {
            service.quickExtract(pdf, UUID.randomUUID(), DocumentType.MISCELLANEOUS);
            System.out.println("EXTRACTION_OK");
        } catch (Exception e) {
            System.out.println("EXTRACTION_FAILED: " + e);
            Throwable c = e.getCause();
            while (c != null) {
                System.out.println("  caused by: " + c);
                c = c.getCause();
            }
            throw e;
        } finally {
            service.destroy();
        }
    }
}
