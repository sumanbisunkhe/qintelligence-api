package com.qpixel.edi.service.impl;

import com.qpixel.edi.dto.ClaimFormData;
import com.qpixel.edi.dto.DocumentLayout;
import com.qpixel.edi.dto.FieldData;
import com.qpixel.edi.entity.Document;
import com.qpixel.edi.entity.DocumentStatus;
import com.qpixel.edi.entity.DocumentType;
import com.qpixel.edi.repository.DocumentRepository;
import com.qpixel.edi.service.DocumentFieldIndexingService;
import com.qpixel.edi.service.QuickExtractionService;
import com.qpixel.edi.service.StorageService;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class DocumentProcessingCompletionTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void completionIsPublishedAfterSearchablePdfAndIndexAreReady(boolean requiresReview) throws Exception {
        UUID id = UUID.randomUUID();
        Document doc = new Document(id, DocumentType.MISCELLANEOUS, "original.pdf", DocumentStatus.UPLOADED);
        DocumentRepository repository = mock(DocumentRepository.class);
        StorageService storage = mock(StorageService.class);
        QuickExtractionService extractor = mock(QuickExtractionService.class);
        DocumentFieldIndexingService index = mock(DocumentFieldIndexingService.class);
        SearchablePdfService pdf = mock(SearchablePdfService.class);
        when(repository.findById(id)).thenReturn(Optional.of(doc));
        when(storage.saveExtractedJson(eq(id), anyString())).thenReturn(Path.of("extracted.json"));
        ClaimFormData result = new ClaimFormData();
        result.setDocumentType("MISCELLANEOUS");
        FieldData layout = new FieldData();
        layout.setConfidence(1);
        layout.setNeedsReview(requiresReview);
        layout.setValue(new DocumentLayout("normalized-top-left", List.of()));
        result.getFields().put("layout", layout);
        when(extractor.quickExtract(any(Path.class), eq(id), any(), any())).thenReturn(result);
        doAnswer(invocation -> { assertEquals(DocumentStatus.VALIDATING, doc.getStatus()); return null; })
                .when(pdf).write(any(), any(), any());
        doAnswer(invocation -> { assertEquals(DocumentStatus.VALIDATING, doc.getStatus()); return null; })
                .when(index).indexDocument(eq(id), any());
        new DocumentProcessingServiceImpl(repository, storage, extractor, index, new ObjectMapper(), pdf).processAsync(id);
        assertEquals(DocumentStatus.REVIEW_REQUIRED, doc.getStatus());
        assertEquals(100, doc.getProgress());
        assertNotNull(doc.getSearchablePdfPath());
    }
}
