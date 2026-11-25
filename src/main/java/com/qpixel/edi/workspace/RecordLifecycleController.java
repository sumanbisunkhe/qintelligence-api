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
    private final DocumentRepository documents;private final JdbcTemplate jdbc;private final AuditService audit;private final com.qpixel.edi.service.StorageService storage;
    public RecordLifecycleController(DocumentRepository documents,JdbcTemplate jdbc,AuditService audit,com.qpixel.edi.service.StorageService storage){this.documents=documents;this.jdbc=jdbc;this.audit=audit;this.storage=storage;}
    public record Retention(boolean legalHold,OffsetDateTime retentionUntil) {}
    private Document lock(UUID id){jdbc.queryForList("SELECT id FROM documents WHERE id=? FOR UPDATE",id);return documents.findById(id).orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Document not found"));}
    private void transferCustody(UUID id,String holder,String location,String reference,String note,String actor) {
        jdbc.update("INSERT INTO document_custody(document_id) VALUES (?) ON CONFLICT(document_id) DO NOTHING",id);
        var current=jdbc.queryForMap("SELECT * FROM document_custody WHERE document_id=? FOR UPDATE",id);
        String fromHolder=Objects.toString(current.get("holder"),null);
        String fromLocation=Objects.toString(current.get("location"),null);
        String fromReference=Objects.toString(current.get("reference"),"");
        if(fromHolder==null) {
            var captured=jdbc.queryForList("SELECT captured_by FROM documents WHERE id=?",id);
            if(!captured.isEmpty()) fromHolder=Objects.toString(captured.get(0).get("captured_by"),null);
        }
        if(fromHolder==null || fromHolder.isBlank()) fromHolder=actor;
        String toLocation=location==null || location.isBlank() ? Objects.toString(fromLocation,"Not recorded") : location;
        String toReference=reference==null ? fromReference : reference;
        long version=((Number)current.get("version")).longValue()+1;
        jdbc.update("UPDATE document_custody SET holder=?,location=?,reference=?,version=?,updated_at=CURRENT_TIMESTAMP WHERE document_id=?",holder,toLocation,toReference,version,id);
        jdbc.update("INSERT INTO document_custody_transfers(id,document_id,version,from_holder,to_holder,from_location,to_location,from_reference,to_reference,note,actor) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                UUID.randomUUID(),id,version,fromHolder,holder,fromLocation,toLocation,fromReference,toReference,note,actor);
        audit.record("DOCUMENT_CUSTODY_TRANSFERRED",id,Map.of("fromHolder",fromHolder,"toHolder",holder,"fromLocation",Objects.toString(fromLocation,"Not recorded"),"toLocation",toLocation,"reference",toReference,"note",note,"version",version));
    }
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
        doc.setReviewState("PENDING_REVIEW");doc.setApproverUserId(null);doc.setApprovalSubmittedBy(null);doc.setStatus(DocumentStatus.REVIEW_REQUIRED);documents.saveAndFlush(doc);
        audit.record("REVIEW_REOPENED",id,Map.of("previousVerifiedVersion",expectedVersion));return doc;
    }
    public record SubmitReview(@jakarta.validation.constraints.NotNull UUID reviewerUserId) {}
    @PostMapping("/submit-review") @Transactional
    public Document submitReview(@PathVariable UUID id,@RequestHeader("If-Match") long expectedVersion,@jakarta.validation.Valid @RequestBody SubmitReview input) {
        var doc=lock(id);
        if(doc.isArchived() || doc.getReviewVersion()!=expectedVersion || doc.getStatus()!=DocumentStatus.REVIEW_REQUIRED || !"PENDING_REVIEW".equals(doc.getReviewState()))
            throw new ResponseStatusException(HttpStatus.CONFLICT,"Only uploaded documents awaiting review can be forwarded");
        var reviewers=jdbc.queryForList("SELECT u.email FROM app_users u JOIN app_roles r ON position(',' || r.code || ',' in ',' || replace(u.roles,' ','') || ',')>0 WHERE u.id=? AND u.enabled=true AND r.code='ROLE_REVIEWER' AND r.is_active=true",input.reviewerUserId());
        if(reviewers.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Select an enabled user with the Reviewer role");
        String reviewer=reviewers.get(0).get("email").toString();
        transferCustody(id,reviewer,null,null,"Document forwarded for review",audit.actor());
        doc.setReviewState("FORWARDED_FOR_REVIEW");
        doc.setForwardedForReview(true);
        doc.setReviewVersion(expectedVersion+1);
        documents.saveAndFlush(doc);
        audit.record("DOCUMENT_FORWARDED_FOR_REVIEW",id,Map.of("reviewerUserId",input.reviewerUserId()));
        return doc;
    }

    public record SubmitApproval(@jakarta.validation.constraints.NotNull UUID approverUserId) {}
    @GetMapping("/approval-assignment") public Map<String,Object> approvalAssignment(@PathVariable UUID id) {
        var doc=documents.findById(id).orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Document not found"));
        if(doc.getApproverUserId()==null) return Map.of();
        return jdbc.queryForList("SELECT id,email FROM app_users WHERE id=?",doc.getApproverUserId()).stream().findFirst().orElse(Map.of());
    }
    @PostMapping("/submit-approval") @Transactional public Document submitApproval(@PathVariable UUID id,@RequestHeader("If-Match") long expectedVersion,@jakarta.validation.Valid @RequestBody SubmitApproval input) {
        var doc=lock(id);
        if(doc.isArchived() || doc.getReviewVersion()!=expectedVersion || doc.getStatus()!=DocumentStatus.REVIEW_REQUIRED || !Set.of("DRAFT","REJECTED").contains(doc.getReviewState()))
            throw new ResponseStatusException(HttpStatus.CONFLICT,"Document must be reviewed and saved before forwarding for approval");
        if(doc.getApprovalSubmittedBy()!=null) throw new ResponseStatusException(HttpStatus.CONFLICT,"Document approval state is inconsistent; refresh before forwarding");
        try {
            var json=java.nio.file.Files.readString(java.nio.file.Path.of(doc.getJsonPath()));
            var mapper=new tools.jackson.databind.ObjectMapper();
            var root=mapper.readTree(json);
            var pages=root.path("fields").path("layout").path("value").path("pages");
            var marks=root.path("fields").path("pageReviews").path("value");
            for(var page:pages) if(!marks.has(String.valueOf(page.path("page").asInt())))
                throw new ResponseStatusException(HttpStatus.CONFLICT,"Review every page before forwarding for approval");
        } catch(java.io.IOException e) { throw new ResponseStatusException(HttpStatus.CONFLICT,"Reviewed document data is unavailable"); }
        var eligible=jdbc.queryForList("SELECT u.email FROM app_users u JOIN app_roles r ON position(',' || r.code || ',' in ',' || replace(u.roles,' ','') || ',')>0 WHERE u.id=? AND u.enabled=true AND r.code='ROLE_APPROVER' AND r.is_active=true",input.approverUserId());
        if(eligible.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Select an enabled user with the Approver role");
        String approver=eligible.get(0).get("email").toString();
        transferCustody(id,approver,null,null,"Document forwarded for approval",audit.actor());
        jdbc.update("DELETE FROM document_approval_page_feedback WHERE document_id=?",id);
        doc.setApproverUserId(input.approverUserId());doc.setApprovalSubmittedBy(audit.actor());doc.setReviewState("PENDING_APPROVAL");documents.saveAndFlush(doc);
        audit.record("DOCUMENT_FORWARDED_FOR_APPROVAL",id,Map.of("version",expectedVersion,"approverUserId",input.approverUserId()));return doc;
    }
    @PostMapping("/undo-approval") @Transactional public Document undoApproval(@PathVariable UUID id,@RequestHeader("If-Match") long expectedVersion,org.springframework.security.core.Authentication auth) {
        var doc=lock(id);
        if(doc.isArchived() || !"PENDING_APPROVAL".equals(doc.getReviewState())) throw new ResponseStatusException(HttpStatus.CONFLICT,"Document is not awaiting approval");
        if(doc.getReviewVersion()!=expectedVersion) throw new ResponseStatusException(HttpStatus.CONFLICT,"Document changed after it was forwarded for approval");
        if(doc.getApprovalSubmittedBy()==null || !doc.getApprovalSubmittedBy().equalsIgnoreCase(auth.getName()))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Only the person who forwarded this document can undo it");
        var last=jdbc.queryForList("SELECT t.from_holder,t.from_location,t.from_reference,t.note,t.to_holder,c.holder AS current_holder FROM document_custody_transfers t JOIN document_custody c ON c.document_id=t.document_id AND c.version=t.version WHERE t.document_id=? ORDER BY t.version DESC LIMIT 1",id);
        if(last.isEmpty() || !"Document forwarded for approval".equals(last.get(0).get("note")) || !Objects.equals(last.get(0).get("to_holder"),last.get(0).get("current_holder")))
            throw new ResponseStatusException(HttpStatus.CONFLICT,"Custody changed after forwarding; contact an administrator before undoing approval");
        var transfer=last.get(0);String returnTo=Objects.toString(transfer.get("from_holder"),"");
        if(returnTo.isBlank()) throw new ResponseStatusException(HttpStatus.CONFLICT,"Original sender could not be determined");
        transferCustody(id,returnTo,Objects.toString(transfer.get("from_location"),"Not recorded"),Objects.toString(transfer.get("from_reference"),""),"Approval forwarding undone; returned to sender",audit.actor());
        jdbc.update("DELETE FROM document_approval_page_feedback WHERE document_id=?",id);
        doc.setReviewState("DRAFT");doc.setStatus(DocumentStatus.REVIEW_REQUIRED);doc.setApproverUserId(null);doc.setApprovalSubmittedBy(null);documents.saveAndFlush(doc);
        audit.record("DOCUMENT_APPROVAL_FORWARD_UNDONE",id,Map.of("version",expectedVersion));return doc;
    }
    @PostMapping("/approval") @Transactional public Document decideApproval(@PathVariable UUID id,@RequestBody Approval input,@RequestHeader("If-Match") long expectedVersion,org.springframework.security.core.Authentication auth) {
        var doc=lock(id);
        if(doc.isArchived() || !"PENDING_APPROVAL".equals(doc.getReviewState())) throw new ResponseStatusException(HttpStatus.CONFLICT,"Document is not awaiting approval");
        if(doc.getReviewVersion()!=expectedVersion) throw new ResponseStatusException(HttpStatus.CONFLICT,"Document changed after it was forwarded for approval");
        requireAssignedApprover(doc,auth.getName());
        if(!Set.of("APPROVE","REJECT").contains(input.decision())) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid approval decision");
        if("REJECT".equals(input.decision())) {
            var feedback=jdbc.queryForList("SELECT page,comment FROM document_approval_page_feedback WHERE document_id=? ORDER BY page",id);
            if(!feedback.isEmpty()) {
                String notes=feedback.stream().map(row->"Page "+row.get("page")+": "+row.get("comment")).reduce((a,b)->a+"\n"+b).orElse("");
                input=new Approval(input.decision(),(input.reason()==null || input.reason().isBlank() ? "" : input.reason()+"\n\n")+notes);
            }
            if(input.reason()==null || input.reason().isBlank()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Explain why approval was rejected");
        }
        if("APPROVE".equals(input.decision())) {
            doc.setReviewState("VERIFIED");doc.setStatus(DocumentStatus.COMPLETED);
            try {
                var mapper=new tools.jackson.databind.ObjectMapper();
                var json=java.nio.file.Files.readString(java.nio.file.Path.of(doc.getJsonPath()));
                var data=mapper.readValue(json,com.qpixel.edi.dto.ClaimFormData.class);data.setStatus("COMPLETED");
                for(var entry:data.getFields().entrySet()) if(!Set.of("rawText","layout","layoutText").contains(entry.getKey())) entry.getValue().setNeedsReview(false);
                var completed=storage.saveCompletedJson(id,mapper.writeValueAsString(data));doc.setJsonPath(completed.toString());doc.setCompletedPath(completed.toString());
            } catch(java.io.IOException e) { throw new ResponseStatusException(HttpStatus.CONFLICT,"Reviewed document data is unavailable"); }
        } else {
            var last=jdbc.queryForList("SELECT t.from_holder,t.from_location,t.from_reference,t.note,t.to_holder,c.holder AS current_holder FROM document_custody_transfers t JOIN document_custody c ON c.document_id=t.document_id AND c.version=t.version WHERE t.document_id=? ORDER BY t.version DESC LIMIT 1",id);
            if(!last.isEmpty() && "Document forwarded for approval".equals(last.get(0).get("note"))) {
                var transfer=last.get(0);
                String returnTo=Objects.toString(transfer.get("from_holder"),"");
                if(!returnTo.isBlank()) transferCustody(id,returnTo,Objects.toString(transfer.get("from_location"),"Not recorded"),Objects.toString(transfer.get("from_reference"),""),"Approval rejected; returned for revision",audit.actor());
            }
            doc.setReviewState("REJECTED");doc.setStatus(DocumentStatus.REVIEW_REQUIRED);doc.setApproverUserId(null);doc.setApprovalSubmittedBy(null);
        }
        if("APPROVE".equals(input.decision())) doc.setApprovalSubmittedBy(null);
        documents.saveAndFlush(doc);audit.record("APPROVAL_"+input.decision(),id,Map.of("version",expectedVersion,"reason",Objects.toString(input.reason(),"")));return doc;
    }
    public record ApprovalPageFeedback(@jakarta.validation.constraints.NotBlank @jakarta.validation.constraints.Size(max=2000) String comment) {}
    @PutMapping("/approval/pages/{page}") @Transactional public Document saveApprovalPageFeedback(@PathVariable UUID id,@PathVariable int page,@RequestBody @jakarta.validation.Valid ApprovalPageFeedback input,@RequestHeader("If-Match") long expectedVersion,org.springframework.security.core.Authentication auth) {
        var doc=lock(id);
        if(doc.isArchived() || !"PENDING_APPROVAL".equals(doc.getReviewState())) throw new ResponseStatusException(HttpStatus.CONFLICT,"Document is not awaiting approval");
        if(doc.getReviewVersion()!=expectedVersion) throw new ResponseStatusException(HttpStatus.CONFLICT,"Document changed after it was forwarded for approval");
        requireAssignedApprover(doc,auth.getName());
        if(page<1) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid document page");
        try {
            var data=new tools.jackson.databind.ObjectMapper().readTree(java.nio.file.Files.readString(java.nio.file.Path.of(doc.getJsonPath())));
            if(data.path("fields").path("layout").path("value").path("pages").findValues("page").stream().noneMatch(value->value.asInt()==page)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Document page not found");
        } catch(java.io.IOException e) { throw new ResponseStatusException(HttpStatus.CONFLICT,"Reviewed document data is unavailable"); }
        jdbc.update("INSERT INTO document_approval_page_feedback(document_id,page,comment,actor,updated_at) VALUES (?,?,?,?,CURRENT_TIMESTAMP) ON CONFLICT(document_id,page) DO UPDATE SET comment=EXCLUDED.comment,actor=EXCLUDED.actor,updated_at=CURRENT_TIMESTAMP",id,page,input.comment().trim(),auth.getName());
        audit.record("APPROVAL_PAGE_FLAGGED",id,Map.of("page",page,"comment",input.comment().trim()));
        return doc;
    }
    private void requireAssignedApprover(Document doc,String email) {
        UUID actor=jdbc.queryForObject("SELECT id FROM app_users WHERE email=? AND enabled=true",UUID.class,email);
        if(doc.getApproverUserId()==null || !doc.getApproverUserId().equals(actor)) throw new ResponseStatusException(HttpStatus.FORBIDDEN,"This document is assigned to a different approver");
        long stillApprover=jdbc.queryForObject("SELECT count(*) FROM app_users u JOIN app_roles r ON position(',' || r.code || ',' in ',' || replace(u.roles,' ','') || ',')>0 WHERE u.id=? AND u.enabled=true AND r.code='ROLE_APPROVER' AND r.is_active=true",Long.class,actor);
        if(stillApprover==0) throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Approver role is required");
    }
    public record Approval(String decision,String reason) {}
}
