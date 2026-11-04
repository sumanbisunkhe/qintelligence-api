package com.qpixel.edi.workspace;

import com.qpixel.edi.repository.DocumentRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import java.time.OffsetDateTime;
import java.security.SecureRandom;

@RestController
public class SharingController {
    private final DocumentRepository documents;private final JdbcTemplate jdbc;private final AuditService audit;private final String base;
    public SharingController(DocumentRepository documents,JdbcTemplate jdbc,AuditService audit,@Value("${app.base-url}") String base){this.documents=documents;this.jdbc=jdbc;this.audit=audit;this.base=base;}
    public record Share(@Min(1) @Max(1440) int expiresInMinutes,@Min(1) long expectedVersion) {}
    @PostMapping("/api/v1/documents/{id}/shares") @Transactional public Map<String,Object> create(@PathVariable UUID id,@Valid @RequestBody Share input) {
        jdbc.queryForList("SELECT id FROM documents WHERE id=? FOR UPDATE",id);
        var doc=documents.findById(id).orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Document not found"));
        if(!"VERIFIED".equals(doc.getReviewState()) || doc.isArchived() || doc.getReviewVersion()!=input.expectedVersion()) throw new ResponseStatusException(HttpStatus.CONFLICT,"Only the current verified version can be shared");
        byte[] random=new byte[32];new SecureRandom().nextBytes(random);String token=Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        UUID grant=UUID.randomUUID();var expiry=OffsetDateTime.now().plusMinutes(input.expiresInMinutes());
        jdbc.update("INSERT INTO share_grants(id,document_id,review_version,token_sha256,expires_at,created_by) VALUES (?,?,?,?,?,?)",grant,id,doc.getReviewVersion(),FileInspection.sha256(token),expiry,audit.actor());
        audit.record("SHARE_CREATED",id,Map.of("grantId",grant,"version",doc.getReviewVersion(),"expiresAt",expiry.toString()));
        return Map.of("id",grant,"url",base+"/api/v1/shared/"+token,"expiresAt",expiry);
    }
    @GetMapping("/api/v1/documents/{id}/shares") public List<Map<String,Object>> list(@PathVariable UUID id) {
        return jdbc.queryForList("SELECT id,review_version,expires_at,revoked,created_by,created_at FROM share_grants WHERE document_id=? ORDER BY created_at DESC LIMIT 100",id);
    }
    @DeleteMapping("/api/v1/documents/{id}/shares/{grant}") @Transactional public void revoke(@PathVariable UUID id,@PathVariable UUID grant) {
        if(jdbc.update("UPDATE share_grants SET revoked=true WHERE document_id=? AND id=?",id,grant)!=1) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Share not found");
        audit.record("SHARE_REVOKED",id,Map.of("grantId",grant));
    }
    @GetMapping("/api/v1/shared/{token}")
    public ResponseEntity<String> read(@PathVariable String token) {
        if(!token.matches("[A-Za-z0-9_-]{43}")) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Share unavailable");
        var rows=jdbc.queryForList("SELECT s.id,s.document_id,s.review_version,v.reviewed_json FROM share_grants s JOIN documents d ON d.id=s.document_id JOIN review_versions v ON v.document_id=s.document_id AND v.version=s.review_version WHERE s.token_sha256=? AND s.revoked=false AND s.expires_at>now() AND d.archived=false",FileInspection.sha256(token));
        if(rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Share unavailable");
        var row=rows.get(0);audit.record("EXTERNAL_RECORD_READ",row.get("document_id"),Map.of("grantId",row.get("id"),"version",row.get("review_version")));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("Referrer-Policy","no-referrer")
            .header("Content-Disposition","attachment; filename=\"verified-record.json\"").contentType(MediaType.APPLICATION_JSON).body(row.get("reviewed_json").toString());
    }
}
