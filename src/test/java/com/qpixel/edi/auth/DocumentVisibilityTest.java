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
        jdbc.execute("CREATE TABLE documents(id uuid PRIMARY KEY,document_name varchar,document_type varchar,document_type_raw varchar,status varchar,captured_by varchar,archived boolean DEFAULT false,updated_at timestamp)");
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
        for(String role:List.of("ROLE_REVIEWER","ROLE_AUDITOR","ROLE_CUSTOM")) {
            SecurityContextHolder.getContext().setAuthentication(auth(role));
            var result=controller.list("","all",0,20);
            assertEquals(1L,result.get("totalElements"));
            assertEquals(1,((List<?>)result.get("content")).size());
            assertEquals(0L,controller.list("","unassigned",0,20).get("totalElements"));
        }
    }
    @Test void custodyGatesDirectAccessAndChangesImmediatelyAfterTransfer() {
        var reviewer=auth("ROLE_REVIEWER");
        assertTrue(DocumentAccess.allowed(jdbc,reviewer,assigned.toString()));
        assertFalse(DocumentAccess.allowed(jdbc,reviewer,other.toString()));
        assertFalse(DocumentAccess.allowed(jdbc,reviewer,unassigned.toString()));
        assertFalse(DocumentAccess.allowed(jdbc,null,assigned.toString()));
        jdbc.update("UPDATE document_custody SET holder='someone@example.test' WHERE document_id=?",assigned);
        assertFalse(DocumentAccess.allowed(jdbc,reviewer,assigned.toString()));
        assertTrue(DocumentAccess.allowed(jdbc,auth("ROLE_AUDITOR","ROLE_OPERATOR"),assigned.toString()));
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
}
