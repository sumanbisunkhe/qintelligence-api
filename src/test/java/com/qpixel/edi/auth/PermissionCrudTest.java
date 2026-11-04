package com.qpixel.edi.auth;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.web.server.ResponseStatusException;
import com.qpixel.edi.workspace.AuditService;
import static org.junit.jupiter.api.Assertions.*;

class PermissionCrudTest {
    @Test void managesDefinitionsAndProtectsSystemAndAssignedPermissions() {
        var jdbc=new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1"));
        jdbc.execute("CREATE TABLE app_permissions(code varchar PRIMARY KEY,name varchar,module varchar,description varchar,admin_only boolean DEFAULT false,system_defined boolean DEFAULT false,module_id uuid)");
        jdbc.execute("CREATE TABLE app_modules(id uuid PRIMARY KEY,name varchar,is_active boolean)");
        for(String name:List.of("Reports","Reporting","Users")) jdbc.update("INSERT INTO app_modules VALUES (?,?,true)",UUID.randomUUID(),name);
        jdbc.execute("CREATE TABLE role_permissions(role_id uuid,permission_code varchar)");
        var audit=new AuditService(jdbc,new tools.jackson.databind.ObjectMapper(),null) { public void record(String action,Object id,Map<String,?> details) {} };
        var controller=new PermissionController(jdbc,audit);
        var input=new PermissionController.Input("reports.export","Export reports","Reports","Download reports",false);
        assertEquals("Export reports",controller.create(input).get("name"));
        assertThrows(ResponseStatusException.class,()->controller.create(input));
        controller.update("reports.export",new PermissionController.Input("reports.export","Export report files","Reporting","Updated",false));
        assertEquals("Reporting",controller.get("reports.export").get("module"));
        assertThrows(ResponseStatusException.class,()->controller.update("reports.export",new PermissionController.Input("reports.other","Other","Reports","",false)));
        jdbc.update("INSERT INTO role_permissions VALUES (?,?)",UUID.randomUUID(),"reports.export");
        assertThrows(ResponseStatusException.class,()->controller.delete("reports.export"));
        assertEquals(false,controller.update("reports.export",new PermissionController.Input("reports.export","Reports","Reports","",true)).get("admin_only"));
        jdbc.update("DELETE FROM role_permissions");controller.delete("reports.export");
        assertThrows(ResponseStatusException.class,()->controller.get("reports.export"));
        jdbc.update("INSERT INTO app_permissions(code,name,module,description,admin_only,system_defined) VALUES ('users.view','View users','Users','',true,true)");
        assertThrows(ResponseStatusException.class,()->controller.delete("users.view"));
        assertEquals(false,controller.update("users.view",new PermissionController.Input("users.view","View users","Users","",false)).get("admin_only"));
        assertEquals("View accounts",controller.update("users.view",new PermissionController.Input("users.view","View accounts","Users","New description",true)).get("name"));
    }
}
