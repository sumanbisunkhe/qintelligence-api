package com.qpixel.edi.workspace;

import com.qpixel.edi.entity.*;
import com.qpixel.edi.repository.DocumentRepository;
import com.qpixel.edi.service.impl.LocalStorageService;
import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SupportingMergeTest {
    @org.junit.jupiter.api.BeforeEach void authenticateOperator() {
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
            new org.springframework.security.authentication.UsernamePasswordAuthenticationToken("operator@example.test","",List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_OPERATOR"))));
    }
    @org.junit.jupiter.api.AfterEach void clearAuthentication() { org.springframework.security.core.context.SecurityContextHolder.clearContext(); }

    @TempDir Path directory;

    @Test void appendsPagesAndRequeuesExistingDocumentWithoutPublishingAnotherDocument() throws Exception {
        Path original=directory.resolve("original.pdf"),support=directory.resolve("support.pdf");
        try(var pdf=new PDDocument()) { pdf.addPage(new PDPage(PDRectangle.A4));pdf.save(original.toFile()); }
        try(var pdf=new PDDocument()) { pdf.addPage(new PDPage(PDRectangle.LETTER));pdf.save(support.toFile()); }
        var target=new Document(UUID.randomUUID(),DocumentType.MISCELLANEOUS,original.toString(),DocumentStatus.COMPLETED);
        target.setClaimId("claim");target.setDocumentName("Claim.pdf");target.setReviewState("VERIFIED");target.setReviewVersion(4);
        target.setJsonPath("old.json");target.setMachineJsonPath("old-machine.json");target.setCompletedPath("old-reviewed.json");
        var draft=new Document(UUID.randomUUID(),DocumentType.MISCELLANEOUS,null,DocumentStatus.DRAFT);
        draft.setCaptureState("OPEN");draft.setClaimId("claim");draft.setSupportingDocumentId(target.getId());
        var jdbc=mock(JdbcTemplate.class);var documents=mock(DocumentRepository.class);var jobs=mock(ProcessingJobs.class);
        var storage=mock(LocalStorageService.class);when(storage.directory("assembled")).thenReturn(directory);
        when(documents.findById(draft.getId())).thenReturn(Optional.of(draft));
        when(documents.findById(target.getId())).thenReturn(Optional.of(target));
        when(jdbc.queryForObject("SELECT count(*) FROM documents d WHERE CAST(d.id AS VARCHAR)=? AND d.forwarded_for_review=false",
                Long.class, target.getId().toString())).thenReturn(1L);
        when(jdbc.queryForList("SELECT capture_state,archived FROM documents WHERE id=? FOR UPDATE",draft.getId()))
            .thenReturn(List.of(Map.of("capture_state","OPEN","archived",false)));
        when(jdbc.queryForList("SELECT * FROM capture_pages WHERE document_id=? AND excluded=false ORDER BY ordinal",draft.getId()))
            .thenReturn(List.of(Map.of("source_path",support.toString(),"source_sha256",FileInspection.sha256(support),"source_page",1,"rotation",90)));
        long key=target.getId().getMostSignificantBits() ^ target.getId().getLeastSignificantBits();
        when(jdbc.queryForObject("SELECT pg_try_advisory_xact_lock(?)",Boolean.class,key)).thenReturn(true);
        var controller=new CaptureController(jdbc,documents,storage,mock(FileInspection.class),mock(ClaimsController.class),jobs,mock(AuditService.class),500);
        var result=controller.finish(draft.getId(),0);
        assertSame(target,result);assertEquals("Claim.pdf",result.getDocumentName());assertEquals(2,result.getPageCount());
        assertEquals(DocumentStatus.QUEUED,result.getStatus());assertEquals("PENDING_REVIEW",result.getReviewState());
        assertEquals(5,result.getReviewVersion());assertNull(result.getJsonPath());assertNull(result.getMachineJsonPath());
        assertTrue(draft.isArchived());assertTrue(Files.exists(original));
        verify(jobs).enqueue(target.getId());verify(jobs,never()).enqueue(draft.getId());
        try(var merged=PDDocument.load(Path.of(result.getOriginalPath()).toFile())) {
            assertEquals(2,merged.getNumberOfPages());
            assertEquals(PDRectangle.A4.getWidth(),merged.getPage(0).getMediaBox().getWidth());
            assertEquals(PDRectangle.LETTER.getWidth(),merged.getPage(1).getMediaBox().getWidth());
            assertEquals(90,merged.getPage(1).getRotation());
        }
        when(jdbc.queryForList("SELECT capture_state,archived FROM documents WHERE id=? FOR UPDATE",draft.getId()))
            .thenReturn(List.of(Map.of("capture_state","FINALIZED","archived",true)));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,()->controller.finish(draft.getId(),0));
    }
}
