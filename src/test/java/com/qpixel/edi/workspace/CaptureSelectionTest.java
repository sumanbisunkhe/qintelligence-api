package com.qpixel.edi.workspace;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import com.qpixel.edi.repository.DocumentRepository;
import com.qpixel.edi.service.impl.LocalStorageService;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.*;

class CaptureSelectionTest {
    @org.junit.jupiter.api.BeforeEach void authenticateOperator() {
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
            new org.springframework.security.authentication.UsernamePasswordAuthenticationToken("operator@example.test","",List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_OPERATOR"))));
    }
    @org.junit.jupiter.api.AfterEach void clearAuthentication() { org.springframework.security.core.context.SecurityContextHolder.clearContext(); }

    @Test void createsNewCaptureWithoutClaimCase() {
        var claims=mock(ClaimsController.class);var documents=mock(DocumentRepository.class);
        var controller=new CaptureController(mock(JdbcTemplate.class),documents,mock(LocalStorageService.class),mock(FileInspection.class),claims,mock(ProcessingJobs.class),mock(AuditService.class),500);
        var doc=controller.start(new CaptureController.Start("existing-claim","New"));
        verifyNoInteractions(claims);
        assertNull(doc.getClaimId());
        assertEquals("New",doc.getDocumentTypeRaw());
        assertEquals("OPEN",doc.getCaptureState());
        verify(documents).saveAndFlush(doc);
    }
    @Test void supportingRequiresExistingDocumentWithoutClaimCase() {
        var claims=mock(ClaimsController.class);var documents=mock(DocumentRepository.class);
        var parent=new com.qpixel.edi.entity.Document(UUID.randomUUID(),com.qpixel.edi.entity.DocumentType.MISCELLANEOUS,null,com.qpixel.edi.entity.DocumentStatus.COMPLETED);
        parent.setClaimId("claim");when(documents.findById(parent.getId())).thenReturn(Optional.of(parent));
        var jdbc=mock(JdbcTemplate.class);
        when(jdbc.queryForObject("SELECT count(*) FROM documents d WHERE CAST(d.id AS VARCHAR)=? AND d.forwarded_for_review=false",
                Long.class, parent.getId().toString())).thenReturn(1L);
        var controller=new CaptureController(jdbc,documents,mock(LocalStorageService.class),mock(FileInspection.class),claims,mock(ProcessingJobs.class),mock(AuditService.class),500);
        assertThrows(ResponseStatusException.class,()->controller.start(new CaptureController.Start("claim","Supporting")));
        var result=controller.start(new CaptureController.Start("claim","Supporting",parent.getId()));
        assertEquals(parent.getId(),result.getSupportingDocumentId());assertNull(result.getClaimId());verifyNoInteractions(claims);
        assertNotEquals(parent.getId(),result.getId());
        parent.setArchived(true);
        assertThrows(ResponseStatusException.class,()->controller.start(new CaptureController.Start("claim","Supporting",parent.getId())));
    }
    @Test void searchesOpenCapturesOfAnyTypeAndExcludesFinalizedAndArchived() {
        var jdbc=new JdbcTemplate(new org.springframework.jdbc.datasource.DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1"));
        jdbc.execute("CREATE TABLE documents(id uuid,document_name varchar,document_type_raw varchar,claim_id varchar,updated_at timestamp with time zone,capture_state varchar,archived boolean,forwarded_for_review boolean DEFAULT false)");
        jdbc.execute("CREATE TABLE document_custody(document_id uuid,holder varchar)");
        jdbc.execute("CREATE TABLE audit_events(resource_id varchar,action varchar,actor varchar)");
        jdbc.execute("CREATE TABLE claim_cases(id varchar,claim_number varchar,claimant_name varchar)");
        jdbc.execute("CREATE TABLE capture_pages(document_id uuid)");
        jdbc.update("INSERT INTO claim_cases VALUES ('claim','CLM-1','Test claimant')");
        var eligible=UUID.randomUUID();
        jdbc.update("INSERT INTO documents(id,document_type_raw,claim_id,updated_at,capture_state,archived) VALUES (?,?,?,CURRENT_TIMESTAMP,'OPEN',false)",eligible,"Supporting","claim");
        jdbc.update("INSERT INTO capture_pages VALUES (?)",eligible);
        jdbc.update("INSERT INTO documents(id,document_type_raw,claim_id,updated_at,capture_state,archived) VALUES (?,?,?,CURRENT_TIMESTAMP,'FINALIZED',false)",UUID.randomUUID(),"Supporting","claim");
        jdbc.update("INSERT INTO documents(id,document_type_raw,claim_id,updated_at,capture_state,archived) VALUES (?,?,?,CURRENT_TIMESTAMP,'OPEN',true)",UUID.randomUUID(),"Supporting","claim");
        jdbc.update("INSERT INTO documents(id,document_type_raw,claim_id,updated_at,capture_state,archived) VALUES (?,?,?,CURRENT_TIMESTAMP,'OPEN',false)",UUID.randomUUID(),"Miscellaneous","claim");
        var controller=new CaptureController(jdbc,mock(DocumentRepository.class),mock(LocalStorageService.class),mock(FileInspection.class),mock(ClaimsController.class),mock(ProcessingJobs.class),mock(AuditService.class),500);
        assertEquals(2,controller.saved("").size());
        assertEquals(3,controller.existing("").size());
        jdbc.update("UPDATE documents SET document_name=? WHERE id=?","Claim form.pdf",eligible);
        var found=controller.saved(eligible.toString().substring(0,8).toUpperCase());
        assertEquals(1,found.size()); assertEquals(eligible,found.get(0).id());
        assertEquals("Claim form.pdf",found.get(0).documentName());
        assertEquals(1,found.get(0).pageCount()); assertEquals("CLM-1",found.get(0).claimNumber());
        assertTrue(controller.saved(UUID.randomUUID().toString()).isEmpty());
        assertThrows(ResponseStatusException.class,()->controller.saved("%"));
    }
}
