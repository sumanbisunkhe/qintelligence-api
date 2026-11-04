package com.qpixel.edi.auth;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.dao.DataIntegrityViolationException;
import com.qpixel.edi.workspace.AuditService;
import java.util.*;

@RestController @RequestMapping("/api/v1/modules")
public class ModuleController {
    public record Input(@NotBlank @Size(max=60) @Pattern(regexp="[a-z][a-z0-9_]*") String code,
        @NotBlank @Size(max=60) String name,@NotNull @Size(max=2000) String description,@NotNull Boolean isActive) {}
    private final JdbcTemplate jdbc;private final AuditService audit;
    public ModuleController(JdbcTemplate jdbc,AuditService audit) {this.jdbc=jdbc;this.audit=audit;}
    @GetMapping public List<Map<String,Object>> list() {
        return jdbc.queryForList("SELECT m.*,(SELECT count(*) FROM app_permissions p WHERE p.module_id=m.id) AS permission_count FROM app_modules m ORDER BY m.name,m.id");
    }
    @GetMapping("/{id}") public Map<String,Object> get(@PathVariable UUID id) {
        var rows=jdbc.queryForList("SELECT m.*,(SELECT count(*) FROM app_permissions p WHERE p.module_id=m.id) AS permission_count FROM app_modules m WHERE m.id=?",id);
        if(rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Module not found");return rows.get(0);
    }
    @PostMapping @ResponseStatus(HttpStatus.CREATED) @Transactional
    public Map<String,Object> create(@Valid @RequestBody Input input) {
        validate(input);UUID id=UUID.randomUUID();
        try { jdbc.update("INSERT INTO app_modules(id,code,name,description,is_active) VALUES (?,?,?,?,?)",id,input.code(),input.name().strip(),input.description().strip(),input.isActive()); }
        catch(DataIntegrityViolationException ex) {throw new ResponseStatusException(HttpStatus.CONFLICT,"Module code or name already exists");}
        audit.record("MODULE_CREATED",id,Map.of("code",input.code()));return get(id);
    }
    @PutMapping("/{id}") @Transactional public Map<String,Object> update(@PathVariable UUID id,@Valid @RequestBody Input input) {
        jdbc.queryForList("SELECT id FROM app_modules WHERE id=? FOR UPDATE",id);var old=get(id);validate(input);
        if(!input.code().equals(old.get("code"))) throw new ResponseStatusException(HttpStatus.CONFLICT,"Module codes cannot be changed");
        if(!input.isActive() && (Boolean.TRUE.equals(old.get("system_defined")) || ((Number)old.get("permission_count")).longValue()>0))
            throw new ResponseStatusException(HttpStatus.CONFLICT,"Modules used by the application or permissions cannot be deactivated");
        try {jdbc.update("UPDATE app_modules SET name=?,description=?,is_active=?,updated_at=now() WHERE id=?",input.name().strip(),input.description().strip(),input.isActive(),id);}
        catch(DataIntegrityViolationException ex) {throw new ResponseStatusException(HttpStatus.CONFLICT,"Module name already exists");}
        jdbc.update("UPDATE app_permissions SET module=? WHERE module_id=?",input.name().strip(),id);
        audit.record("MODULE_UPDATED",id,Map.of("code",input.code()));return get(id);
    }
    @DeleteMapping("/{id}") @ResponseStatus(HttpStatus.NO_CONTENT) @Transactional public void delete(@PathVariable UUID id) {
        jdbc.queryForList("SELECT id FROM app_modules WHERE id=? FOR UPDATE",id);var old=get(id);
        if(Boolean.TRUE.equals(old.get("system_defined")) || ((Number)old.get("permission_count")).longValue()>0)
            throw new ResponseStatusException(HttpStatus.CONFLICT,"Modules used by the application or permissions cannot be deleted");
        try {jdbc.update("DELETE FROM app_modules WHERE id=?",id);}
        catch(DataIntegrityViolationException ex) {throw new ResponseStatusException(HttpStatus.CONFLICT,"This module is used by permissions");}
        audit.record("MODULE_DELETED",id,Map.of("code",old.get("code")));
    }
    private void validate(Input input) {if(input.name().isBlank()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Module name is required");}
}
