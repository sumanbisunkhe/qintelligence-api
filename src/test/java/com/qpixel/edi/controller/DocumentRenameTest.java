package com.qpixel.edi.controller;

import com.qpixel.edi.entity.Document;
import com.qpixel.edi.repository.DocumentRepository;
import com.qpixel.edi.workspace.AuditService;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DocumentRenameTest {
    @Test void renamePreservesStoredFileAndExtraction() {
        var repository = mock(DocumentRepository.class);
        var audit = mock(AuditService.class);
        var controller = new DocumentController(repository,null,null,null,null,null,"",null,null,audit,null,null,null);
        UUID id = UUID.randomUUID();
        var document = new Document();
        document.setId(id); document.setDocumentName("Old.pdf");
        document.setOriginalPath("/storage/source.pdf"); document.setJsonPath("/storage/extraction.json");
        when(repository.findById(id)).thenReturn(Optional.of(document));
        assertEquals(200, controller.rename(id, new DocumentController.RenameInput(" New.pdf ")).getStatusCode().value());
        assertEquals("New.pdf", document.getDocumentName());
        assertEquals("/storage/source.pdf", document.getOriginalPath());
        assertEquals("/storage/extraction.json", document.getJsonPath());
        verify(repository).save(document);
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> controller.rename(id, new DocumentController.RenameInput("Invalid\nname")));
    }
    @Test void unknownDocumentReturnsNotFound() {
        var repository = mock(DocumentRepository.class);
        var controller = new DocumentController(repository,null,null,null,null,null,"",null,null,null,null,null,null);
        UUID id = UUID.randomUUID(); when(repository.findById(id)).thenReturn(Optional.empty());
        assertEquals(404, controller.rename(id, new DocumentController.RenameInput("New.pdf")).getStatusCode().value());
    }
}
