package com.qpixel.edi.auth;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import static org.junit.jupiter.api.Assertions.*;

class PermissionServiceTest {
    @Test void combinesActiveRolePermissionsAndImmediatelyReflectsRevocation() {
        var jdbc=new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1"));
        jdbc.execute("CREATE TABLE document_custody(document_id varchar,holder varchar)");
        jdbc.update("INSERT INTO document_custody VALUES ('123','user')");
        jdbc.execute("CREATE TABLE app_permissions(code varchar PRIMARY KEY,admin_only boolean DEFAULT false)");
        jdbc.execute("CREATE TABLE app_roles(id uuid PRIMARY KEY,code varchar,is_active boolean)");
        jdbc.execute("CREATE TABLE role_permissions(role_id uuid,permission_code varchar)");
        for(var code:List.of("documents.view","documents.review","records.transfer")) jdbc.update("INSERT INTO app_permissions(code) VALUES (?)",code);
        var viewer=UUID.randomUUID();var reviewer=UUID.randomUUID();var inactive=UUID.randomUUID();
        jdbc.update("INSERT INTO app_roles VALUES (?,'ROLE_VIEWER',true)",viewer);
        jdbc.update("INSERT INTO app_roles VALUES (?,'ROLE_CHECKER',true)",reviewer);
        jdbc.update("INSERT INTO app_roles VALUES (?,'ROLE_INACTIVE',false)",inactive);
        jdbc.update("INSERT INTO role_permissions VALUES (?,'documents.view')",viewer);
        jdbc.update("INSERT INTO role_permissions VALUES (?,'documents.review')",reviewer);
        jdbc.update("INSERT INTO role_permissions VALUES (?,'records.transfer')",inactive);
        jdbc.update("INSERT INTO app_permissions(code,admin_only) VALUES ('users.view',true)");
        jdbc.update("INSERT INTO role_permissions VALUES (?,'users.view')",viewer);
        var service=new PermissionService(jdbc);
        var auth=new UsernamePasswordAuthenticationToken("user","",List.of(new SimpleGrantedAuthority("ROLE_VIEWER"),new SimpleGrantedAuthority("ROLE_CHECKER"),new SimpleGrantedAuthority("ROLE_INACTIVE")));
        assertEquals(List.of("documents.review","documents.view","users.view"),service.effective(auth));
        assertTrue(service.allowed(auth,"PUT","/api/v1/documents/123/pages/1/review"));
        assertFalse(service.allowed(auth,"PUT","/api/v1/documents/123/review"));
        assertFalse(service.allowed(auth,"DELETE","/api/v1/documents/123"));
        assertFalse(service.allowed(auth,"POST","/api/v1/documents/123/unknown"));
        jdbc.update("DELETE FROM role_permissions WHERE role_id=?",reviewer);
        assertFalse(service.allowed(auth,"PUT","/api/v1/documents/123/review"));
        assertFalse(service.has(auth,"records.transfer"));
        assertFalse(service.allowed(auth,"GET","/api/v1/users/search"));
        var administrator=new UsernamePasswordAuthenticationToken("admin","",List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));
        assertFalse(service.allowed(administrator,"GET","/api/v1/users/search"));
        assertTrue(service.allowed(auth,"GET","/api/v1/users/123"));
        jdbc.update("INSERT INTO app_permissions(code) VALUES ('users.view_all')");
        jdbc.update("INSERT INTO role_permissions VALUES (?,'users.view_all')",viewer);
        assertTrue(service.allowed(auth,"GET","/api/v1/users/search"));
        assertFalse(service.allowed(auth,"DELETE","/api/v1/users/123"));
        assertEquals(List.of(),service.effective(null));
    }
    @Test void classifiesEverySensitiveWorkflowSeparately() {
        assertEquals("documents.capture",PermissionService.required("POST","/api/v1/captures/123/finalize"));
        assertEquals("documents.edit",PermissionService.required("PATCH","/api/v1/documents/123/pages/1/category"));
        assertEquals("documents.audit",PermissionService.required("GET","/api/v1/documents/123/versions/2/changes"));
        assertEquals("documents.edit",PermissionService.required("POST","/api/v1/documents/123/lifecycle/restore"));
        assertEquals("documents.edit",PermissionService.required("DELETE","/api/v1/documents/123/shares/456"));
        assertEquals("documents.rename",PermissionService.required("PATCH","/api/v1/documents/123/name"));
        assertEquals("documents.edit",PermissionService.required("POST","/api/v1/documents/123/retry"));
        assertEquals("documents.download",PermissionService.required("POST","/api/v1/documents/123/exchange"));
        assertEquals("records.transfer",PermissionService.required("PUT","/api/v1/records/123/custody"));
        assertEquals("records.history",PermissionService.required("GET","/api/v1/records/123/transfers"));
        assertEquals("users.view_all",PermissionService.required("GET","/api/v1/users/search"));
        assertEquals("users.create",PermissionService.required("POST","/api/v1/users"));
        assertEquals("users.create",PermissionService.required("POST","/api/v1/auth/users"));
        assertEquals("users.edit",PermissionService.required("PUT","/api/v1/users/123"));
        assertEquals("users.delete",PermissionService.required("DELETE","/api/v1/users/123"));
        assertEquals("roles.edit",PermissionService.required("PUT","/api/v1/roles/123"));
        assertEquals("permissions.assign",PermissionService.required("PUT","/api/v1/roles/123/permissions"));
        assertEquals("modules.view_all",PermissionService.required("GET","/api/v1/modules"));
        assertNull(PermissionService.required("DELETE","/api/v1/records/123"));
    }
    @Test void broaderReadsWorkWithoutGrantingWritesOrTransferHistoryImplicitly() {
        var jdbc=new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1"));
        jdbc.execute("CREATE TABLE app_permissions(code varchar PRIMARY KEY)");
        jdbc.execute("CREATE TABLE app_roles(id uuid PRIMARY KEY,code varchar,is_active boolean)");
        jdbc.execute("CREATE TABLE role_permissions(role_id uuid,permission_code varchar)");
        jdbc.execute("CREATE TABLE document_custody(document_id varchar,holder varchar)");
        jdbc.update("INSERT INTO document_custody VALUES ('123','user')");
        var id=UUID.randomUUID();jdbc.update("INSERT INTO app_roles VALUES (?,'ROLE_REVIEWER',true)",id);
        for(String code:List.of("documents.view_all","records.view_all")) {
            jdbc.update("INSERT INTO app_permissions VALUES (?)",code);jdbc.update("INSERT INTO role_permissions VALUES (?,?)",id,code);
        }
        var auth=new UsernamePasswordAuthenticationToken("user","",List.of(new SimpleGrantedAuthority("ROLE_REVIEWER")));
        var service=new PermissionService(jdbc);
        assertTrue(service.allowed(auth,"GET","/api/v1/documents"));
        assertTrue(service.allowed(auth,"GET","/api/v1/records"));
        assertTrue(service.allowed(auth,"GET","/api/v1/records/123"));
        assertFalse(service.allowed(auth,"GET","/api/v1/records/123/transfers"));
        assertFalse(service.allowed(auth,"PUT","/api/v1/records/123/custody"));
        assertFalse(service.allowed(auth,"PATCH","/api/v1/documents/123/name"));
        jdbc.update("INSERT INTO app_permissions VALUES ('records.history_all')");
        jdbc.update("INSERT INTO role_permissions VALUES (?,'records.history_all')",id);
        assertTrue(service.allowed(auth,"GET","/api/v1/records/123/transfers"));
    }

}
