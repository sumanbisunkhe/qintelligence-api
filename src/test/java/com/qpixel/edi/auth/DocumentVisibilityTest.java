package com.qpixel.edi.auth;

import com.qpixel.edi.workspace.RecordsController;
import com.qpixel.edi.workspace.AuditService;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class DocumentVisibilityTest {
    private final JdbcTemplate jdbc=new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1"));
    private final UUID assigned=UUID.randomUUID(),other=UUID.randomUUID(),unassigned=UUID.randomUUID();
    private Authentication auth(String... roles) {
        return new UsernamePasswordAuthenticationToken("reviewer@example.test","",Arrays.stream(roles).map(SimpleGrantedAuthority::new).toList());
    }
    @BeforeEach void setup() {
        jdbc.execute("CREATE TABLE documents(id uuid PRIMARY KEY,document_name varchar,document_type varchar,document_type_raw varchar,status varchar,captured_by varchar,archived boolean DEFAULT false,forwarded_for_review boolean DEFAULT false,updated_at timestamp,review_state varchar,approver_user_id uuid,approval_submitted_by varchar)");
        jdbc.execute("CREATE TABLE app_users(id uuid PRIMARY KEY,email varchar,enabled boolean)");
        jdbc.execute("CREATE TABLE document_custody(document_id uuid PRIMARY KEY,holder varchar,location varchar,reference varchar,version bigint,updated_at timestamp)");
        for(var id:List.of(assigned,other,unassigned)) jdbc.update("INSERT INTO documents(id,document_name,captured_by) VALUES (?,'Claim','reviewer@example.test')",id);
        jdbc.update("INSERT INTO document_custody(document_id,holder) VALUES (?,'Reviewer@Example.Test')",assigned);
        jdbc.update("INSERT INTO document_custody(document_id,holder) VALUES (?,'someone@example.test')",other);
    }
    @AfterEach void clear() { SecurityContextHolder.clearContext(); }
    @Test void onlyThreeRolesSeeAllRecords() {
        var controller=new RecordsController(jdbc,mock(AuditService.class));
        for(String role:List.of("ROLE_ADMIN","ROLE_SUPERVISOR","ROLE_OPERATOR")) {
            SecurityContextHolder.getContext().setAuthentication(auth(role));
            assertNull(DocumentAccess.viewer());
            assertEquals(3L,controller.list("","all",0,20).get("totalElements"));
        }
        for(String role:List.of("ROLE_REVIEWER","ROLE_APPROVER","ROLE_CUSTOM")) {
            SecurityContextHolder.getContext().setAuthentication(auth(role));
            var result=controller.list("","all",0,20);
            assertEquals(1L,result.get("totalElements"));
            assertEquals(1,((List<?>)result.get("content")).size());
            assertEquals(0L,controller.list("","unassigned",0,20).get("totalElements"));
        }
    }
    @Test void claimCasesRequireVisibleDocumentsForScopedRoles() {
        jdbc.execute("CREATE TABLE document_folders(id uuid PRIMARY KEY,name varchar,created_by varchar,created_at timestamp,updated_at timestamp)");
        jdbc.execute("CREATE TABLE document_folder_documents(folder_id uuid,document_id uuid)");
        UUID visible=UUID.randomUUID(), hidden=UUID.randomUUID(), empty=UUID.randomUUID();
        jdbc.update("INSERT INTO document_folders(id,name) VALUES (?,'Visible'),(?,'Hidden'),(?,'Empty')",visible,hidden,empty);
        jdbc.update("INSERT INTO document_folder_documents VALUES (?,?),(?,?),(?,?)",visible,assigned,visible,other,hidden,other);
        var controller=new com.qpixel.edi.workspace.FileFolderController(jdbc,null,null,null,null,null);

        for(String role:List.of("ROLE_ADMIN","ROLE_SUPERVISOR","ROLE_OPERATOR")) {
            SecurityContextHolder.getContext().setAuthentication(auth(role));
            assertEquals(3,controller.list("").size());
            assertEquals(hidden, controller.list(" HIDD ").get(0).get("id"));
            assertTrue(controller.list("%").isEmpty());
        }
        SecurityContextHolder.getContext().setAuthentication(auth("ROLE_REVIEWER"));
        assertTrue(controller.list("hidden").isEmpty());
        var cases=controller.list("VISIBLE");
        assertEquals(1,cases.size());
        assertEquals(visible,cases.get(0).get("id"));
        assertEquals(1L,cases.get(0).get("document_count"));
        var error=assertThrows(org.springframework.web.server.ResponseStatusException.class,()->controller.documents(hidden));
        assertEquals(404,error.getStatusCode().value());

        UUID approverId=UUID.randomUUID();
        jdbc.update("INSERT INTO app_users VALUES (?,'reviewer@example.test',true)",approverId);
        jdbc.update("UPDATE documents SET review_state='PENDING_APPROVAL',approver_user_id=? WHERE id=?",approverId,other);
        SecurityContextHolder.getContext().setAuthentication(auth("ROLE_APPROVER"));
        assertEquals(2,controller.list("").size());
        jdbc.update("UPDATE documents SET archived=true WHERE id=?",other);
        assertEquals(1,controller.list("").size());
    }
    @Test void availableClaimDocumentsExcludeAssignedAndForwardedDocuments() {
        jdbc.execute("ALTER TABLE documents ADD COLUMN capture_state varchar");
        jdbc.execute("CREATE TABLE document_folders(id uuid PRIMARY KEY)");
        jdbc.execute("CREATE TABLE document_folder_documents(folder_id uuid,document_id uuid)");
        UUID folder = UUID.randomUUID();
        jdbc.update("INSERT INTO document_folders VALUES (?)", folder);
        jdbc.update("INSERT INTO document_folder_documents VALUES (?,?)", folder, assigned);
        jdbc.update("UPDATE documents SET forwarded_for_review=true WHERE id=?", other);
        var settings = mock(com.qpixel.edi.workspace.ScanSettingsController.class);
        var controller = new com.qpixel.edi.workspace.FileFolderController(jdbc, null, null, null, settings, null);

        SecurityContextHolder.getContext().setAuthentication(auth("ROLE_OPERATOR"));
        var matches = controller.availableDocuments(folder, "cLaIm");
        assertEquals(1, matches.size());
        assertEquals(unassigned, matches.get(0).get("id"));
        assertTrue(controller.availableDocuments(folder, assigned.toString()).isEmpty());
    }
    @Test void addingDocumentAlreadyInAnotherClaimCaseReturnsConflict() {
        jdbc.execute("CREATE TABLE document_folders(id uuid PRIMARY KEY)");
        jdbc.execute("CREATE TABLE document_folder_documents(folder_id uuid,document_id uuid)");
        UUID source = UUID.randomUUID(), target = UUID.randomUUID();
        jdbc.update("INSERT INTO document_folders VALUES (?),(?)", source, target);
        jdbc.update("INSERT INTO document_folder_documents VALUES (?,?)", source, assigned);
        var repository = mock(com.qpixel.edi.repository.DocumentRepository.class);
        org.mockito.Mockito.when(repository.findById(assigned))
            .thenReturn(Optional.of(new com.qpixel.edi.entity.Document()));
        var controller = new com.qpixel.edi.workspace.FileFolderController(jdbc, repository, null, null, null, null);

        SecurityContextHolder.getContext().setAuthentication(auth("ROLE_OPERATOR"));
        var error = assertThrows(org.springframework.web.server.ResponseStatusException.class,
            () -> controller.add(target, new com.qpixel.edi.workspace.FileFolderController.AddDocuments(List.of(assigned))));
        assertEquals(409, error.getStatusCode().value());
        assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM document_folder_documents", Long.class));
    }
    @Test void forwardingRevokesOperatorAccessAfterReviewStateChanges() {
        jdbc.update("UPDATE documents SET forwarded_for_review=true,review_state='DRAFT' WHERE id=?",assigned);
        var operator=auth("ROLE_OPERATOR");
        assertFalse(DocumentAccess.allowed(jdbc,operator,assigned.toString()));
        assertTrue(DocumentAccess.allowed(jdbc,operator,other.toString()));
        assertTrue(DocumentAccess.allowed(jdbc,auth("ROLE_SUPERVISOR"),assigned.toString()));
        assertTrue(DocumentAccess.allowed(jdbc,auth("ROLE_REVIEWER"),assigned.toString()));
        SecurityContextHolder.getContext().setAuthentication(operator);
        var records=new RecordsController(jdbc,mock(AuditService.class)).list("","all",0,20);
        assertEquals(2L,records.get("totalElements"));
    }
    @Test void custodyGatesDirectAccessAndChangesImmediatelyAfterTransfer() {
        var reviewer=auth("ROLE_REVIEWER");
        assertTrue(DocumentAccess.allowed(jdbc,reviewer,assigned.toString()));
        assertFalse(DocumentAccess.allowed(jdbc,reviewer,other.toString()));
        assertFalse(DocumentAccess.allowed(jdbc,reviewer,unassigned.toString()));
        assertFalse(DocumentAccess.allowed(jdbc,null,assigned.toString()));
        jdbc.update("UPDATE document_custody SET holder='someone@example.test' WHERE document_id=?",assigned);
        assertFalse(DocumentAccess.allowed(jdbc,reviewer,assigned.toString()));
        assertTrue(DocumentAccess.allowed(jdbc,auth("ROLE_APPROVER","ROLE_OPERATOR"),assigned.toString()));
    }
    @Test void viewAllPermissionCannotBypassRoleScope() {
        jdbc.execute("CREATE TABLE app_roles(id uuid PRIMARY KEY,code varchar,is_active boolean)");
        jdbc.execute("CREATE TABLE app_permissions(code varchar PRIMARY KEY)");
        jdbc.execute("CREATE TABLE role_permissions(role_id uuid,permission_code varchar)");
        var role=UUID.randomUUID();jdbc.update("INSERT INTO app_roles VALUES (?,'ROLE_REVIEWER',true)",role);
        for(String code:List.of("documents.view","documents.view_all","documents.download","documents.audit","records.view","records.view_all","documents.archive")) {
            jdbc.update("INSERT INTO app_permissions VALUES (?)",code);jdbc.update("INSERT INTO role_permissions VALUES (?,?)",role,code);
        }
        var service=new PermissionService(jdbc);var reviewer=auth("ROLE_REVIEWER");
        for(String suffix:List.of("","/original","/history","/pages/1/image")) {
            assertTrue(service.allowed(reviewer,"GET","/api/v1/documents/"+assigned+suffix));
            assertFalse(service.allowed(reviewer,"GET","/api/v1/documents/"+other+suffix));
        }
        assertFalse(service.allowed(reviewer,"GET","/api/v1/records/"+other+"/transfers"));
        assertFalse(service.allowed(reviewer,"DELETE","/api/v1/documents/"+other));
    }
    @Test void assignedApproverCanSeePendingApprovalDocument() {
        var approverId=UUID.randomUUID(); var documentId=UUID.randomUUID();
        jdbc.update("INSERT INTO app_users(id,email,enabled) VALUES (?,'approver@example.test',true)",approverId);
        jdbc.update("INSERT INTO documents(id,document_name,review_state,approver_user_id) VALUES (?,'Forwarded claim','PENDING_APPROVAL',?)",documentId,approverId);
        var approver=new UsernamePasswordAuthenticationToken("approver@example.test","",List.of(new SimpleGrantedAuthority("ROLE_APPROVER")));
        assertTrue(DocumentAccess.allowed(jdbc,approver,documentId.toString()));
        assertFalse(DocumentAccess.allowed(jdbc,auth("ROLE_APPROVER"),other.toString()));
    }
}
