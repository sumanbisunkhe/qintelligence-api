package com.qpixel.edi.workspace;

import java.time.OffsetDateTime;
import java.util.*;
import com.qpixel.edi.entity.DocumentTypeDefinition;
import com.qpixel.edi.repository.DocumentTypeRepository;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.*;

class DocumentTypeControllerTest {
    @Test void createsUpdatesListsAndDeletesTypesWithAudit() {
        var repository=mock(DocumentTypeRepository.class);
        var audit=mock(AuditService.class);
        var controller=new DocumentTypeController(repository,audit);
        when(repository.saveAndFlush(any())).thenAnswer(call -> {
            DocumentTypeDefinition type=call.getArgument(0);
            if(type.getId()==null) { type.setId(UUID.randomUUID()); type.setCreatedAt(OffsetDateTime.now()); }
            type.setUpdatedAt(OffsetDateTime.now()); return type;
        });
        var created=controller.create(new DocumentTypeController.Input("  Driving licence  ","  Identity  ",true));
        assertEquals("Driving licence",created.name()); assertEquals("Identity",created.description()); assertTrue(created.isActive()); assertNotNull(created.createdAt());
        var entity=new DocumentTypeDefinition(); entity.setId(created.id());entity.setName(created.name());entity.setCreatedAt(created.createdAt());
        when(repository.findById(created.id())).thenReturn(Optional.of(entity));
        var updated=controller.update(created.id(),new DocumentTypeController.Input("Licence","Updated",false));
        assertFalse(updated.isActive()); assertEquals(created.createdAt(),updated.createdAt());
        assertEquals("Licence",controller.get(created.id()).name());
        when(repository.findByIsActiveTrueOrderByNameAsc()).thenReturn(List.of());
        assertTrue(controller.active().isEmpty());
        controller.delete(created.id());verify(repository).delete(entity);
        verify(audit).record(eq("DOCUMENT_TYPE_CREATED"),eq(created.id()),anyMap());
        verify(audit).record(eq("DOCUMENT_TYPE_UPDATED"),eq(created.id()),anyMap());
        verify(audit).record(eq("DOCUMENT_TYPE_DELETED"),eq(created.id()),anyMap());
    }
    @Test void rejectsDuplicateBlankAndUnknownTypes() {
        var repository=mock(DocumentTypeRepository.class);
        var controller=new DocumentTypeController(repository,mock(AuditService.class));
        when(repository.existsByNameIgnoreCaseAndIdNot(eq("licence"),any())).thenReturn(true);
        assertEquals(409,assertThrows(ResponseStatusException.class,()->controller.create(new DocumentTypeController.Input("licence","",true))).getStatusCode().value());
        assertEquals(400,assertThrows(ResponseStatusException.class,()->controller.create(new DocumentTypeController.Input("   ","",true))).getStatusCode().value());
        assertEquals(404,assertThrows(ResponseStatusException.class,()->controller.get(UUID.randomUUID())).getStatusCode().value());
        verify(repository,never()).saveAndFlush(any());
    }
}
