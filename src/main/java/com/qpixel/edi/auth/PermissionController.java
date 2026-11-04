package com.qpixel.edi.auth;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import com.qpixel.edi.workspace.AuditService;

@RestController @RequestMapping("/api/v1")
public class PermissionController {
    private final JdbcTemplate jdbc;private final AuditService audit;
    public PermissionController(JdbcTemplate jdbc,AuditService audit) {this.jdbc=jdbc;this.audit=audit;}
    public record Assignment(@NotNull @Min(0) Long expectedVersion,@NotNull @Size(max=100) List<@NotBlank String> permissions) {}
    @GetMapping("/permissions") public List<Map<String,Object>> catalog() {return jdbc.queryForList("SELECT * FROM app_permissions ORDER BY module,name");}
    public record Input(@NotBlank @Size(max=80) @Pattern(regexp="[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)+") String code,
            @NotBlank @Size(max=100) String name,@NotBlank @Size(max=60) String module,
            @NotNull @Size(max=2000) String description,@NotNull Boolean adminOnly) {}
    @GetMapping("/permissions/{code}") public Map<String,Object> get(@PathVariable String code) {
        var rows=jdbc.queryForList("SELECT * FROM app_permissions WHERE code=?",code);
        if(rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Permission not found");return rows.get(0);
    }
    @PostMapping("/permissions") @ResponseStatus(HttpStatus.CREATED) @Transactional
    public Map<String,Object> create(@Valid @RequestBody Input input) {
        validate(input);var module=resolveModule(input.module(),null);
        try { jdbc.update("INSERT INTO app_permissions(code,name,module,description,admin_only,module_id) VALUES (?,?,?,?,?,?)",input.code(),input.name().strip(),module.get("name"),input.description().strip(),false,module.get("id")); }
        catch(org.springframework.dao.DuplicateKeyException ex) { throw new ResponseStatusException(HttpStatus.CONFLICT,"Permission code already exists"); }
        audit.record("PERMISSION_CREATED",input.code(),Map.of("name",input.name()));return get(input.code());
    }
    @PutMapping("/permissions/{code}") @Transactional
    public Map<String,Object> update(@PathVariable String code,@Valid @RequestBody Input input) {
        validate(input);var module=resolveModule(input.module(),Objects.toString(get(code).get("module"),""));
        jdbc.queryForList("SELECT code FROM app_permissions WHERE code=? FOR UPDATE",code);var old=get(code);
        if(!code.equals(input.code())) throw new ResponseStatusException(HttpStatus.CONFLICT,"Permission codes cannot be changed");
        jdbc.update("UPDATE app_permissions SET name=?,module=?,description=?,admin_only=?,module_id=? WHERE code=?",input.name().strip(),module.get("name"),input.description().strip(),false,module.get("id"),code);
        audit.record("PERMISSION_UPDATED",code,Map.of("name",input.name()));return get(code);
    }
    @DeleteMapping("/permissions/{code}") @ResponseStatus(HttpStatus.NO_CONTENT) @Transactional
    public void delete(@PathVariable String code) {
        jdbc.queryForList("SELECT code FROM app_permissions WHERE code=? FOR UPDATE",code);var old=get(code);
        if(Boolean.TRUE.equals(old.get("system_defined"))) throw new ResponseStatusException(HttpStatus.CONFLICT,"Application permissions cannot be deleted");
        if(assignedPermission(code)) throw new ResponseStatusException(HttpStatus.CONFLICT,"Remove this permission from all roles before deleting it");
        try { jdbc.update("DELETE FROM app_permissions WHERE code=?",code); }
        catch(org.springframework.dao.DataIntegrityViolationException ex) { throw new ResponseStatusException(HttpStatus.CONFLICT,"This permission is assigned to a role"); }
        audit.record("PERMISSION_DELETED",code,Map.of());
    }
    private boolean assignedPermission(String code) { return jdbc.queryForObject("SELECT count(*) FROM role_permissions WHERE permission_code=?",Long.class,code)>0; }
    private Map<String,Object> resolveModule(String name,String previous) {
        var rows=jdbc.queryForList("SELECT id,name,is_active FROM app_modules WHERE lower(name)=lower(?) FOR UPDATE",name.strip());
        if(rows.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Select a module from Master Settings");
        var module=rows.get(0);
        if(!Boolean.TRUE.equals(module.get("is_active")) && !name.strip().equalsIgnoreCase(Objects.toString(previous,"")))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Choose an active module");
        return module;
    }
    private void validate(Input input) {
        if(input.name().isBlank() || input.module().isBlank()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Name and module are required");
    }
    @GetMapping("/roles/{id}/permissions") public Map<String,Object> assigned(@PathVariable UUID id) {
        var role=role(id);
        var codes=jdbc.query("SELECT permission_code FROM role_permissions WHERE role_id=? ORDER BY permission_code",(rs,n)->rs.getString(1),id);
        return Map.of("permissions",codes,"version",role.get("permission_version"),"administrator",false);
    }
    @PutMapping("/roles/{id}/permissions") @Transactional public Map<String,Object> assign(@PathVariable UUID id,@Valid @RequestBody Assignment input) {
        jdbc.queryForList("SELECT id FROM app_roles ORDER BY id FOR UPDATE");var role=role(id);
        if(((Number)role.get("permission_version")).longValue()!=input.expectedVersion()) throw new ResponseStatusException(HttpStatus.CONFLICT,"Role permissions changed. Close and reopen this dialog before saving");
        var valid=new HashSet<>(jdbc.query("SELECT code FROM app_permissions ORDER BY code FOR UPDATE",(rs,n)->rs.getString(1)));
        var requested=new TreeSet<>(input.permissions());
        if(!valid.containsAll(requested)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Unknown permission");
        // Operational actions need access to their parent workspace.
        if(requested.stream().anyMatch(p->p.startsWith("documents.") && !p.equals("documents.view") && !p.equals("documents.capture")) && !requested.contains("documents.view"))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Document actions require View claims");
        if(requested.contains("documents.capture") && !requested.contains("documents.view")) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Manual upload requires View claims");
        if(requested.stream().anyMatch(p->p.startsWith("records.") && !p.equals("records.view")) && !requested.contains("records.view") && !requested.contains("records.view_all")) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Record actions require View records");
        if(!requested.contains("permissions.assign") && jdbc.queryForObject("SELECT count(*) FROM role_permissions WHERE role_id=? AND permission_code='permissions.assign'",Long.class,id)>0) {
            long managers=jdbc.queryForObject("SELECT count(DISTINCT u.id) FROM app_users u JOIN app_roles r ON position(',' || r.code || ',' in ',' || replace(u.roles,' ','') || ',')>0 JOIN role_permissions rp ON rp.role_id=r.id WHERE u.enabled=true AND r.is_active=true AND r.id<>? AND rp.permission_code='permissions.assign'",Long.class,id);
            if(managers==0) throw new ResponseStatusException(HttpStatus.CONFLICT,"Keep access control assigned to at least one active role with an enabled user");
        }
        jdbc.update("DELETE FROM role_permissions WHERE role_id=?",id);
        for(String code:requested) jdbc.update("INSERT INTO role_permissions(role_id,permission_code) VALUES (?,?)",id,code);
        jdbc.update("UPDATE app_roles SET permission_version=permission_version+1,permissions_initialized=true,updated_at=now() WHERE id=?",id);
        audit.record("ROLE_PERMISSIONS_UPDATED",id,Map.of("permissions",requested));return assigned(id);
    }
    private Map<String,Object> role(UUID id) {
        var rows=jdbc.queryForList("SELECT code,permission_version FROM app_roles WHERE id=?",id);
        if(rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Role not found");return rows.get(0);
    }
}
