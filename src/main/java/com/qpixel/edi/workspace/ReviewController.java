package com.qpixel.edi.workspace;
import com.qpixel.edi.dto.ClaimFormData;
import com.qpixel.edi.entity.Document;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.*;
import java.io.IOException;
@RestController @RequestMapping("/api/v1/documents/{id}")
public class ReviewController {
    private final com.qpixel.edi.auth.PermissionService permissions;private final ReviewService reviews;private final JdbcTemplate jdbc;
    private final tools.jackson.databind.ObjectMapper mapper;
    public ReviewController(ReviewService reviews,JdbcTemplate jdbc,tools.jackson.databind.ObjectMapper mapper,com.qpixel.edi.auth.PermissionService permissions){this.permissions=permissions;this.reviews=reviews;this.jdbc=jdbc;this.mapper=mapper;}
    public record Review(@Min(0) long expectedVersion,@NotBlank String decision,@Size(max=2000) String reason,@NotNull ClaimFormData data) {}
    @PutMapping("/review") public Document save(@PathVariable UUID id,@Valid @RequestBody Review input,org.springframework.security.core.Authentication auth) throws IOException {
        if(!"REJECTED".equals(reviews.reviewState(id))) require(auth,"documents.edit");
        if(!"DRAFT".equals(input.decision())) require(auth,"documents.review");
        if("PENDING_APPROVAL".equals(reviews.reviewState(id))) throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT,"Document is locked while pending approval");
        return reviews.save(id,input.expectedVersion(),input.decision(),input.reason(),input.data());
    }
    public record PageReview(@Min(0) long expectedVersion,boolean approved,Map<String,Object> page) {}
    @PutMapping("/pages/{page}/review") public Document savePage(@PathVariable UUID id,@PathVariable int page,@Valid @RequestBody PageReview input,org.springframework.security.core.Authentication auth) throws IOException {
        if(input.approved()) {
            if(auth.getAuthorities().stream().anyMatch(role -> "ROLE_OPERATOR".equals(role.getAuthority())))
                throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN,"Operators cannot mark pages as reviewed");
            require(auth,"documents.review");
        }
        String state = reviews.reviewState(id);
        if(!"REJECTED".equals(state) && (!input.approved() || input.page()!=null)) require(auth,"documents.edit");
        if("PENDING_APPROVAL".equals(state)) throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT,"Document is locked while pending approval");
        return reviews.savePage(id,page,input.expectedVersion(),input.approved(),input.page());
    }
    private void require(org.springframework.security.core.Authentication auth,String permission) {
        if(!permissions.has(auth,permission)) throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN,"Missing permission: "+permission);
    }
    private static final String HISTORY = """
        SELECT 'review' AS kind, CAST(version AS VARCHAR) AS item_id, version, decision, actor, reason, sha256,
               CAST(NULL AS VARCHAR) AS action, CAST(NULL AS VARCHAR) AS details, created_at
          FROM review_versions WHERE document_id=?
        UNION ALL
        SELECT 'event' AS kind, CAST(id AS VARCHAR) AS item_id, CAST(NULL AS BIGINT) AS version,
               CAST(NULL AS VARCHAR) AS decision, actor, CAST(NULL AS VARCHAR) AS reason,
               CAST(NULL AS VARCHAR) AS sha256, action, details, created_at
          FROM audit_events WHERE resource_id=?
           AND action NOT IN ('DOCUMENT_READ','REVIEW_DRAFT','REVIEW_VERIFIED','REVIEW_REJECTED')
        """;
    @GetMapping("/history") public Map<String,Object> history(@PathVariable UUID id,
            @RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="10") int size) {
        if(page<0 || size<1 || size>100) throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST,"Invalid history pagination");
        long total=jdbc.queryForObject("SELECT count(*) FROM ("+HISTORY+") activity",Long.class,id,id.toString());
        long totalPages=(total+size-1)/size;
        int current=(int)Math.min(page,Math.max(0,totalPages-1));
        var rows=jdbc.queryForList("SELECT * FROM ("+HISTORY+") activity ORDER BY created_at DESC, version DESC NULLS LAST, kind, item_id DESC LIMIT ? OFFSET ?",id,id.toString(),size,(long)current*size);
        var reviews=new ArrayList<Map<String,Object>>();
        var events=new ArrayList<Map<String,Object>>();
        for(var row:rows) {
            if("review".equals(row.get("kind"))) reviews.add(row);
            else { row.put("id",row.get("item_id")); events.add(row); }
        }
        return Map.of("reviews",reviews,"events",events,"page",current,"size",size,"totalElements",total,"totalPages",totalPages);
    }
    @GetMapping("/versions/{version}/changes") public Map<String,Object> changes(@PathVariable UUID id,@PathVariable long version) {
        var rows=jdbc.queryForList("SELECT reviewed_json,machine_json FROM review_versions WHERE document_id=? AND version=?",id,version);
        if(rows.isEmpty()) throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND,"Version not found");
        var previous=jdbc.queryForList("SELECT reviewed_json FROM review_versions WHERE document_id=? AND version<? ORDER BY version DESC LIMIT 1",id,version);
        String before=(String)(previous.isEmpty() ? rows.get(0).get("machine_json") : previous.get(0).get("reviewed_json"));
        String after=(String)rows.get(0).get("reviewed_json");
        return Map.of("version",version,"changes",ReviewChanges.compare(mapper.readTree(before),mapper.readTree(after)));
    }
    @GetMapping("/versions/{version}") public Map<String,Object> version(@PathVariable UUID id,@PathVariable long version) {
        var rows=jdbc.queryForList("SELECT version,decision,actor,reason,reviewed_json,sha256,created_at FROM review_versions WHERE document_id=? AND version=?",id,version);
        if(rows.isEmpty()) throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND,"Version not found");return rows.get(0);
    }
}
