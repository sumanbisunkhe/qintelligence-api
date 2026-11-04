package com.qpixel.edi.workspace;
import com.qpixel.edi.entity.*;
import com.qpixel.edi.repository.DocumentRepository;
import org.springframework.web.bind.annotation.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import java.time.OffsetDateTime;
import java.util.*;
@RestController @RequestMapping("/api/v1/documents/{id}/lifecycle") public class RecordLifecycleController {
    private final DocumentRepository documents;private final JdbcTemplate jdbc;private final AuditService audit;
    public RecordLifecycleController(DocumentRepository documents,JdbcTemplate jdbc,AuditService audit){this.documents=documents;this.jdbc=jdbc;this.audit=audit;}
    public record Retention(boolean legalHold,OffsetDateTime retentionUntil) {}
    private Document lock(UUID id){jdbc.queryForList("SELECT id FROM documents WHERE id=? FOR UPDATE",id);return documents.findById(id).orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Document not found"));}
    @PutMapping("/retention") @Transactional public Document retention(@PathVariable UUID id,@RequestBody Retention input) {
        var doc=lock(id);doc.setLegalHold(input.legalHold());doc.setRetentionUntil(input.retentionUntil());documents.saveAndFlush(doc);
        audit.record("RETENTION_UPDATED",id,Map.of("legalHold",input.legalHold(),"retentionUntil",Objects.toString(input.retentionUntil(),"unspecified")));return doc;
    }
    @PostMapping("/restore") @Transactional public Document restore(@PathVariable UUID id) {
        var doc=lock(id);doc.setArchived(false);documents.saveAndFlush(doc);audit.record("DOCUMENT_RESTORED",id,Map.of());return doc;
    }
    @PostMapping("/reopen") @Transactional public Document reopen(@PathVariable UUID id,@RequestHeader("If-Match") long expectedVersion) {
        var doc=lock(id);
        if(doc.isArchived() || !"VERIFIED".equals(doc.getReviewState()) || doc.getReviewVersion()!=expectedVersion) throw new ResponseStatusException(HttpStatus.CONFLICT,"Verified document changed or is unavailable");
        doc.setReviewState("PENDING_REVIEW");doc.setStatus(DocumentStatus.REVIEW_REQUIRED);documents.saveAndFlush(doc);
        audit.record("REVIEW_REOPENED",id,Map.of("previousVerifiedVersion",expectedVersion));return doc;
    }
}
