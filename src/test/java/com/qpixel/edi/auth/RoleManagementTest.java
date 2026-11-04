package com.qpixel.edi.auth;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.web.server.ResponseStatusException;
import com.qpixel.edi.workspace.AuditService;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class RoleManagementTest {
    @Test void managesCustomRolesAndProtectsAssignedAndBuiltInRoles() {
        var jdbc=new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1"));
        jdbc.execute("CREATE TABLE app_roles(id uuid PRIMARY KEY,code varchar UNIQUE,name varchar,description varchar,is_active boolean,built_in boolean DEFAULT false,updated_at timestamp)");
        jdbc.execute("CREATE TABLE app_users(roles varchar)");
        var controller=new RoleController(jdbc,mock(AuditService.class));
        var input=new RoleController.Input("ROLE_MANAGER","Manager","Custom team role",true);
        var created=controller.create(input);UUID id=(UUID)created.get("id");
        assertEquals("ROLE_MANAGER",created.get("code"));
        controller.update(id,new RoleController.Input("ROLE_MANAGER","Team manager","Updated",true));
        assertEquals("Team manager",controller.get(id).get("name"));
        assertThrows(ResponseStatusException.class,()->controller.create(input));
        assertThrows(ResponseStatusException.class,()->controller.update(id,new RoleController.Input("ROLE_ADMIN","Manager","",true)));
        jdbc.update("INSERT INTO app_users VALUES ('ROLE_MANAGER')");
        assertThrows(ResponseStatusException.class,()->controller.delete(id));
        assertThrows(ResponseStatusException.class,()->controller.update(id,new RoleController.Input("ROLE_MANAGER","Manager","",false)));
        jdbc.update("DELETE FROM app_users");controller.delete(id);
        assertThrows(ResponseStatusException.class,()->controller.get(id));
        var admin=UUID.randomUUID();jdbc.update("INSERT INTO app_roles(id,code,name,description,is_active,built_in) VALUES (?,'ROLE_ADMIN','Admin','',true,true)",admin);
        assertThrows(ResponseStatusException.class,()->controller.delete(admin));
    }
}
