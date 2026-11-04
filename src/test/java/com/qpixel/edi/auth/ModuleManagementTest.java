package com.qpixel.edi.auth;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.web.server.ResponseStatusException;
import com.qpixel.edi.workspace.AuditService;
import static org.junit.jupiter.api.Assertions.*;

class ModuleManagementTest {
    @Test void managesModulesAndMaintainsPermissionAssociations() {
        var jdbc=new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1"));
        jdbc.execute("CREATE TABLE app_modules(id uuid PRIMARY KEY,code varchar UNIQUE,name varchar UNIQUE,description varchar,is_active boolean,system_defined boolean DEFAULT false,updated_at timestamp)");
        jdbc.execute("CREATE TABLE app_permissions(code varchar PRIMARY KEY,module varchar,module_id uuid REFERENCES app_modules(id))");
        var audit=new AuditService(jdbc,new tools.jackson.databind.ObjectMapper(),null) { public void record(String action,Object id,Map<String,?> details) {} };
        var controller=new ModuleController(jdbc,audit);
        var input=new ModuleController.Input("reports","Reports","Report management",true);
        var created=controller.create(input);var id=(UUID)created.get("id");
        assertEquals("Reports",created.get("name"));
        assertThrows(ResponseStatusException.class,()->controller.create(input));
        assertThrows(ResponseStatusException.class,()->controller.update(id,new ModuleController.Input("other","Reports","",true)));
        jdbc.update("INSERT INTO app_permissions VALUES ('reports.export','Reports',?)",id);
        controller.update(id,new ModuleController.Input("reports","Reporting","Renamed",true));
        assertEquals("Reporting",jdbc.queryForObject("SELECT module FROM app_permissions WHERE code='reports.export'",String.class));
        assertEquals(1L,((Number)controller.get(id).get("permission_count")).longValue());
        assertThrows(ResponseStatusException.class,()->controller.delete(id));
        assertThrows(ResponseStatusException.class,()->controller.update(id,new ModuleController.Input("reports","Reporting","",false)));
        jdbc.update("DELETE FROM app_permissions");controller.delete(id);
        assertThrows(ResponseStatusException.class,()->controller.get(id));
        var core=UUID.randomUUID();jdbc.update("INSERT INTO app_modules(id,code,name,description,is_active,system_defined) VALUES (?,'claims','Claims','',true,true)",core);
        assertThrows(ResponseStatusException.class,()->controller.delete(core));
        assertThrows(ResponseStatusException.class,()->controller.update(core,new ModuleController.Input("claims","Claims","",false)));
    }
}
