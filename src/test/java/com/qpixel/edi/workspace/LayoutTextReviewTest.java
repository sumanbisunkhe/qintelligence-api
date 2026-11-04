package com.qpixel.edi.workspace;

import com.qpixel.edi.dto.*;
import com.qpixel.edi.entity.*;
import com.qpixel.edi.repository.DocumentRepository;
import com.qpixel.edi.service.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;
import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.*;

class LayoutTextReviewTest {
    @TempDir Path directory;
    FieldData field(Object value) { var field = new FieldData(); field.setValue(value); return field; }
    @Test void persistsTextCorrectionsAndRetainsMachineEvidence() throws Exception {
        var mapper = new ObjectMapper();
        var machine = new ClaimFormData();
        machine.getFields().put("rawText", field("Original OCR"));
        machine.getFields().put("layout", field(Map.of("pages", List.of(Map.of("page", 1)))));
        Path original = directory.resolve("machine.json");
        Files.writeString(original, mapper.writeValueAsString(machine));
        UUID id = UUID.randomUUID();
        var doc = new Document(id, DocumentType.MISCELLANEOUS, "scan.pdf", DocumentStatus.REVIEW_REQUIRED);
        doc.setMachineJsonPath(original.toString()); doc.setJsonPath(original.toString());
        var repository = mock(DocumentRepository.class); when(repository.findById(id)).thenReturn(Optional.of(doc));
        var storage = mock(StorageService.class);
        when(storage.saveCompletedJson(eq(id), anyString())).thenAnswer(call -> {
            Path path = directory.resolve("review.json"); Files.writeString(path, call.getArgument(1)); return path;
        });
        var service = new ReviewService(mock(JdbcTemplate.class), repository, storage, mock(DocumentFieldIndexingService.class), mapper, mock(AuditService.class));
        var correction = new ClaimFormData();
        correction.getFields().put("rawText", field("Overwritten OCR"));
        correction.getFields().put("reviewedText", field("Corrected Nepali text १२३"));
        correction.getFields().put("reviewedLayout", field(Map.of("pages", List.of(Map.of("page", 1, "blocks", List.of(Map.of("text", "Corrected Nepali text १२३")))))));
        service.save(id, 0, "DRAFT", "Layout correction", correction);
        var saved = mapper.readValue(Files.readString(Path.of(doc.getJsonPath())), ClaimFormData.class);
        assertEquals("Original OCR", saved.getFields().get("rawText").getValue());
        assertEquals("Corrected Nepali text १२३", saved.getFields().get("reviewedText").getValue());
        assertNotNull(saved.getFields().get("reviewedLayout"));
        assertEquals(1, doc.getReviewVersion());
        assertEquals("DRAFT", doc.getReviewState());
        assertEquals(mapper.writeValueAsString(machine), Files.readString(original));
    }
    @Test void reviewsPagesIndividuallyAndPreventsBulkApproval() throws Exception {
        var mapper = new ObjectMapper();
        var machine = new ClaimFormData();
        machine.getFields().put("layout", field(Map.of("pages", List.of(
                Map.of("page",1,"blocks",List.of(Map.of("text","First"))),
                Map.of("page",2,"blocks",List.of(Map.of("text","Second")))))));
        Path original = directory.resolve("pages.json");
        Files.writeString(original, mapper.writeValueAsString(machine));
        UUID id = UUID.randomUUID();
        var doc = new Document(id,DocumentType.MISCELLANEOUS,"scan.pdf",DocumentStatus.REVIEW_REQUIRED);
        doc.setMachineJsonPath(original.toString()); doc.setJsonPath(original.toString());
        var repository = mock(DocumentRepository.class); when(repository.findById(id)).thenReturn(Optional.of(doc));
        var storage = mock(StorageService.class);
        when(storage.saveCompletedJson(eq(id),anyString())).thenAnswer(call -> {
            Path path=directory.resolve("pages-reviewed.json"); Files.writeString(path,call.getArgument(1)); return path;
        });
        var audit=mock(AuditService.class); when(audit.actor()).thenReturn("reviewer@example.test");
        var service=new ReviewService(mock(JdbcTemplate.class),repository,storage,mock(DocumentFieldIndexingService.class),mapper,audit);
        machine.getFields().put("pageReviews",field(Map.of("1",true,"2",true)));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,()->service.save(id,0,"VERIFIED","Bypass",machine));
        service.savePage(id,1,0,true,Map.of("page",1,"blocks",List.of(Map.of("text","Correct first"))));
        assertEquals("DRAFT",doc.getReviewState());
        var saved=mapper.readValue(Files.readString(Path.of(doc.getJsonPath())),ClaimFormData.class);
        assertTrue(((Map<?,?>)saved.getFields().get("pageReviews").getValue()).containsKey("1"));
        assertFalse(((Map<?,?>)saved.getFields().get("pageReviews").getValue()).containsKey("2"));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,()->service.savePage(id,2,0,true,null));
        service.savePage(id,1,1,false,Map.of("page",1,"blocks",List.of(Map.of("text","Edited again"))));
        saved=mapper.readValue(Files.readString(Path.of(doc.getJsonPath())),ClaimFormData.class);
        assertTrue(((Map<?,?>)saved.getFields().get("pageReviews").getValue()).isEmpty());
        service.savePage(id,2,2,true,null);
        assertEquals("DRAFT",doc.getReviewState());
        service.savePage(id,1,3,true,null);
        assertEquals("VERIFIED",doc.getReviewState());
        assertEquals(4,doc.getReviewVersion());
        saved=mapper.readValue(Files.readString(Path.of(doc.getJsonPath())),ClaimFormData.class);
        assertEquals("Edited again\n[PAGE_BREAK]\nSecond",saved.getFields().get("reviewedText").getValue());
        assertEquals("First",mapper.readTree(Files.readString(original)).path("fields").path("layout").path("value").path("pages").get(0).path("blocks").get(0).path("text").asText());
    }
}
