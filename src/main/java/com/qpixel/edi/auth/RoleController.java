package com.qpixel.edi.auth;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.dao.DuplicateKeyException;
import com.qpixel.edi.workspace.AuditService;
import java.util.*;

@RestController @RequestMapping("/api/v1/roles")
public class RoleController {
    public record Input(@NotBlank @Pattern(regexp="ROLE_[A-Z][A-Z0-9_]{0,58}") String code,
        @NotBlank @Size(max=100) String name,@NotNull @Size(max=2000) String description,@NotNull Boolean isActive) {}
    private final JdbcTemplate jdbc;private final AuditService audit;
    public RoleController(JdbcTemplate jdbc,AuditService audit) {this.jdbc=jdbc;this.audit=audit;}
    @GetMapping public List<Map<String,Object>> list() {return jdbc.queryForList("SELECT * FROM app_roles ORDER BY CASE code WHEN 'ROLE_ADMIN' THEN 0 WHEN 'ROLE_SUPERVISOR' THEN 1 WHEN 'ROLE_OPERATOR' THEN 2 WHEN 'ROLE_REVIEWER' THEN 3 WHEN 'ROLE_APPROVER' THEN 4 ELSE 5 END,lower(name),code,id");}
    @GetMapping("/{id}") public Map<String,Object> get(@PathVariable UUID id) {
        var rows=jdbc.queryForList("SELECT * FROM app_roles WHERE id=?",id);
        if(rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Role not found");return rows.get(0);
    }
    @PostMapping @ResponseStatus(HttpStatus.CREATED) @Transactional
    public Map<String,Object> create(@Valid @RequestBody Input input) {
        UUID id=UUID.randomUUID();validateName(input);
        try {jdbc.update("INSERT INTO app_roles(id,code,name,description,is_active) VALUES (?,?,?,?,?)",id,input.code(),input.name().strip(),input.description().strip(),input.isActive());}
        catch(DuplicateKeyException ex) {throw new ResponseStatusException(HttpStatus.CONFLICT,"Role code already exists");}
        audit.record("ROLE_CREATED",id,Map.of("code",input.code()));return get(id);
    }
    @PutMapping("/{id}") @Transactional public Map<String,Object> update(@PathVariable UUID id,@Valid @RequestBody Input input) {
        jdbc.queryForList("SELECT id FROM app_roles WHERE id=? FOR UPDATE",id);var old=get(id);validateName(input);
        if(!old.get("code").equals(input.code())) throw new ResponseStatusException(HttpStatus.CONFLICT,"Role codes cannot be changed");
        if(!input.isActive() && (Boolean.TRUE.equals(old.get("built_in")) || assigned(input.code())))
            throw new ResponseStatusException(HttpStatus.CONFLICT,"Built-in or assigned roles cannot be deactivated");
        jdbc.update("UPDATE app_roles SET name=?,description=?,is_active=?,updated_at=now() WHERE id=?",input.name().strip(),input.description().strip(),input.isActive(),id);
        audit.record("ROLE_UPDATED",id,Map.of("code",input.code()));return get(id);
    }
    @DeleteMapping("/{id}") @ResponseStatus(HttpStatus.NO_CONTENT) @Transactional public void delete(@PathVariable UUID id) {
        jdbc.queryForList("SELECT id FROM app_roles WHERE id=? FOR UPDATE",id);var old=get(id);
        if(Boolean.TRUE.equals(old.get("built_in")) || assigned(old.get("code").toString()))
            throw new ResponseStatusException(HttpStatus.CONFLICT,"Built-in or assigned roles cannot be deleted");
        jdbc.update("DELETE FROM app_roles WHERE id=?",id);audit.record("ROLE_DELETED",id,Map.of("code",old.get("code")));
    }
    private boolean assigned(String code) {return jdbc.queryForObject("SELECT count(*) FROM app_users WHERE position(? in (',' || replace(roles,' ','') || ','))>0",Long.class,","+code+",")>0;}
    private void validateName(Input input) {if(input.name().isBlank()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Role name is required");}
}
