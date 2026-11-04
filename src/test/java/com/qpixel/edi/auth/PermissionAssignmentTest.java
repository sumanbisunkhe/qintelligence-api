package com.qpixel.edi.auth;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.web.server.ResponseStatusException;
import com.qpixel.edi.workspace.AuditService;
import static org.junit.jupiter.api.Assertions.*;

class PermissionAssignmentTest {
    @Test void delegatesEveryPermissionWithoutRoleRestrictionsAndProtectsLastManager() {
        var jdbc=new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1"));
        jdbc.execute("CREATE TABLE app_permissions(code varchar PRIMARY KEY,name varchar,module varchar,description varchar,admin_only boolean DEFAULT false)");
        jdbc.execute("CREATE TABLE app_roles(id uuid PRIMARY KEY,code varchar,is_active boolean DEFAULT true,permission_version bigint DEFAULT 0,permissions_initialized boolean DEFAULT false,updated_at timestamp)");
        jdbc.execute("CREATE TABLE app_users(id uuid,roles varchar,enabled boolean)");
        jdbc.execute("CREATE TABLE role_permissions(role_id uuid,permission_code varchar,PRIMARY KEY(role_id,permission_code))");
        for(String code:List.of("documents.view","documents.review","users.view","permissions.assign")) jdbc.update("INSERT INTO app_permissions(code) VALUES (?)",code);
        var role=UUID.randomUUID();var admin=UUID.randomUUID();
        jdbc.update("INSERT INTO app_roles(id,code) VALUES (?,'ROLE_CUSTOM')",role);
        jdbc.update("INSERT INTO app_roles(id,code) VALUES (?,'ROLE_ADMIN')",admin);
        jdbc.update("INSERT INTO app_users VALUES (?,'ROLE_CUSTOM',true)",UUID.randomUUID());
        jdbc.update("INSERT INTO app_users VALUES (?,'ROLE_ADMIN',true)",UUID.randomUUID());
        var audit=new AuditService(jdbc,new tools.jackson.databind.ObjectMapper(),null) { public void record(String action,Object id,Map<String,?> details) {} };
        var controller=new PermissionController(jdbc,audit);
        assertEquals(List.of("documents.view"),controller.assign(admin,new PermissionController.Assignment(0L,List.of("documents.view"))).get("permissions"));
        assertThrows(ResponseStatusException.class,()->controller.assign(role,new PermissionController.Assignment(0L,List.of("unknown"))));
        assertThrows(ResponseStatusException.class,()->controller.assign(role,new PermissionController.Assignment(0L,List.of("documents.review"))));
        assertEquals(List.of("users.view"),controller.assign(role,new PermissionController.Assignment(0L,List.of("users.view"))).get("permissions"));
        var assigned=controller.assign(role,new PermissionController.Assignment(1L,List.of("documents.view","documents.review","documents.view")));
        assertEquals(List.of("documents.review","documents.view"),assigned.get("permissions"));assertEquals(2L,assigned.get("version"));
        assertThrows(ResponseStatusException.class,()->controller.assign(role,new PermissionController.Assignment(1L,List.of())));
        controller.assign(role,new PermissionController.Assignment(2L,List.of("permissions.assign")));
        assertThrows(ResponseStatusException.class,()->controller.assign(role,new PermissionController.Assignment(3L,List.of())));
        controller.assign(admin,new PermissionController.Assignment(1L,List.of("permissions.assign")));
        assertEquals(List.of(),controller.assign(role,new PermissionController.Assignment(3L,List.of())).get("permissions"));
    }
}
