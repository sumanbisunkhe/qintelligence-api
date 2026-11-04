package com.qpixel.edi.workspace;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import java.util.*;
import java.time.LocalDate;

@org.springframework.stereotype.Service // Retained for legacy data compatibility; claim-case routes are retired.
public class ClaimsController {
    private final JdbcTemplate jdbc;private final AuditService audit;
    public ClaimsController(JdbcTemplate jdbc,AuditService audit){this.jdbc=jdbc;this.audit=audit;}
    public enum Category { MOTOR,HEALTH,LIFE,PROPERTY,TRAVEL,MARINE,OTHER }
    public record ClaimInput(@Size(max=100) String claimNumber,@Size(max=100) String policyNumber,
        @NotBlank @Size(max=250) String claimantName,@NotNull Category insuranceCategory,
        LocalDate incidentDate,@Size(max=100) String physicalReference) {}
    public record Movement(@NotBlank @Size(max=500) String location,@NotBlank @Size(max=150) String custodian,@Min(0) long expectedVersion) {}
    @GetMapping public List<Map<String,Object>> list(@RequestParam(defaultValue="") String q,@RequestParam(defaultValue="0") int page) {
        if(page<0 || q.length()>250) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid search");
        return jdbc.queryForList("SELECT * FROM claim_cases WHERE id ILIKE ? OR claimant_name ILIKE ? OR claim_number ILIKE ? OR policy_number ILIKE ? ORDER BY created_at DESC LIMIT 50 OFFSET ?","%"+q+"%","%"+q+"%","%"+q+"%","%"+q+"%",page*50L);
    }
    @GetMapping("/{id}") public Map<String,Object> get(@PathVariable String id) {
        var rows=jdbc.queryForList("SELECT * FROM claim_cases WHERE id=?",id);
        if(rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Claim not found");return rows.get(0);
    }
    @PostMapping @Transactional public Map<String,Object> create(@Valid @RequestBody ClaimInput input) {
        String id=UUID.randomUUID().toString();
        jdbc.update("INSERT INTO claim_cases(id,claim_number,policy_number,claimant_name,insurance_category,incident_date,physical_reference,created_by) VALUES (?,?,?,?,?,?,?,?)",
            id,input.claimNumber(),input.policyNumber(),input.claimantName(),input.insuranceCategory().name(),input.incidentDate(),input.physicalReference(),audit.actor());
        audit.record("CLAIM_CREATED",id,Map.of("category",input.insuranceCategory()));return get(id);
    }
    public String ensure(String id) {
        String resolved=id==null || id.isBlank() ? UUID.randomUUID().toString() : id;
        if(resolved.length()>100) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Claim identifier is too long");
        jdbc.update("INSERT INTO claim_cases(id,created_by) VALUES (?,?) ON CONFLICT(id) DO NOTHING",resolved,audit.actor());return resolved;
    }
    @PutMapping("/{id}/location") @Transactional public Map<String,Object> move(@PathVariable String id,@Valid @RequestBody Movement input) {
        var previous=get(id);
        int changed=jdbc.update("UPDATE claim_cases SET physical_location=?,custodian=?,version=version+1,updated_at=now() WHERE id=? AND version=?",
            input.location(),input.custodian(),id,input.expectedVersion());
        if(changed!=1) throw new ResponseStatusException(HttpStatus.CONFLICT,"Claim changed; reload before moving");
        jdbc.update("INSERT INTO physical_movements(id,claim_id,from_location,to_location,custodian,actor) VALUES (?,?,?,?,?,?)",
            UUID.randomUUID(),id,previous.get("physical_location"),input.location(),input.custodian(),audit.actor());
        audit.record("PHYSICAL_MOVEMENT",id,Map.of("location",input.location(),"custodian",input.custodian()));return get(id);
    }
    @GetMapping("/{id}/movements") public List<Map<String,Object>> movements(@PathVariable String id) {
        get(id);return jdbc.queryForList("SELECT * FROM physical_movements WHERE claim_id=? ORDER BY created_at DESC LIMIT 200",id);
    }
}
