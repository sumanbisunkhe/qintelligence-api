package com.qpixel.edi.workspace;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/records")
public class RecordsController {
    private final JdbcTemplate jdbc;
    private final AuditService audit;
    public RecordsController(JdbcTemplate jdbc,AuditService audit) { this.jdbc=jdbc;this.audit=audit; }
    public record Transfer(@NotBlank @Size(max=254) String holder,@NotBlank @Size(max=500) String location,
        @NotNull @Size(max=100) String reference,@NotBlank @Size(max=2000) String note,@Min(0) long expectedVersion) {}
    private static final String FROM=" FROM documents d LEFT JOIN document_custody c ON c.document_id=d.id ";
    @GetMapping public Map<String,Object> list(@RequestParam(defaultValue="") String q,@RequestParam(defaultValue="all") String state,
            @RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="20") int size) {
        if(q.length()>250 || page<0 || size<1 || size>100 || !Set.of("all","assigned","unassigned").contains(state))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid record filters");
        String where=" WHERE d.archived=false AND (lower(CAST(d.id AS VARCHAR)) LIKE ? OR lower(coalesce(d.document_name,'')) LIKE ? OR lower(coalesce(c.holder,d.captured_by,'')) LIKE ? OR lower(coalesce(c.location,'')) LIKE ? OR lower(coalesce(c.reference,'')) LIKE ?)";
        if(state.equals("assigned")) where+=" AND coalesce(c.holder,d.captured_by) IS NOT NULL";
        if(state.equals("unassigned")) where+=" AND coalesce(c.holder,d.captured_by) IS NULL";
        String term="%"+q.strip().toLowerCase(Locale.ROOT)+"%";
        var values=new ArrayList<Object>(List.of(term,term,term,term,term));
        String viewer=com.qpixel.edi.auth.DocumentAccess.viewer();
        if(viewer!=null) { where+=" AND (lower(c.holder)=? OR (d.review_state='PENDING_APPROVAL' AND lower(d.approval_submitted_by)=?))"; values.add(viewer); values.add(viewer); }
        where+=com.qpixel.edi.auth.DocumentAccess.forwardedFilter();
        Object[] args=values.toArray();
        long total=jdbc.queryForObject("SELECT count(*)"+FROM+where,Long.class,args);
        long pages=(total+size-1)/size;
        int current=(int)Math.min(page,Math.max(0,pages-1));
        var params=new ArrayList<Object>(Arrays.asList(args));params.add(size);params.add((long)current*size);
        var rows=jdbc.queryForList("SELECT d.id,d.document_name,d.document_type,d.document_type_raw,d.status,d.captured_by,coalesce(c.holder,d.captured_by) AS holder,c.location,c.reference,coalesce(c.version,0) AS version,c.updated_at"+FROM+where+" ORDER BY coalesce(c.updated_at,d.updated_at) DESC,d.id LIMIT ? OFFSET ?",params.toArray());
        return Map.of("content",rows,"page",current,"size",size,"totalElements",total,"totalPages",pages);
    }
    @GetMapping("/{id}") public Map<String,Object> record(@PathVariable UUID id) {
        var rows=jdbc.queryForList("SELECT d.id,d.document_name,d.document_type,d.document_type_raw FROM documents d WHERE d.id=? AND d.archived=false",id);
        if(rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Record not found");
        return rows.get(0);
    }
    @GetMapping("/holders") public List<Map<String,Object>> holders() {
        return jdbc.queryForList("SELECT id,email FROM app_users WHERE enabled=true ORDER BY lower(email),id");
    }
    @PutMapping("/{id}/custody") @Transactional
    public Map<String,Object> transfer(@PathVariable UUID id,@Valid @RequestBody Transfer input) {
        var docs=jdbc.queryForList("SELECT id,archived,captured_by FROM documents WHERE id=? FOR UPDATE",id);
        if(docs.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Document not found");
        if(Boolean.TRUE.equals(docs.get(0).get("archived"))) throw new ResponseStatusException(HttpStatus.CONFLICT,"Archived documents cannot be transferred");
        jdbc.update("INSERT INTO document_custody(document_id) VALUES (?) ON CONFLICT(document_id) DO NOTHING",id);
        var previous=new HashMap<>(jdbc.queryForMap("SELECT * FROM document_custody WHERE document_id=?",id));
        if(previous.get("holder")==null) previous.put("holder",docs.get(0).get("captured_by"));
        if(((Number)previous.get("version")).longValue()!=input.expectedVersion()) throw new ResponseStatusException(HttpStatus.CONFLICT,"Custody changed. Refresh records before transferring.");
        String holder=input.holder().strip(),location=input.location().strip(),reference=input.reference().strip(),note=input.note().strip();
        if(holder.isBlank() || location.isBlank() || note.isBlank()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Holder, location and transfer note are required");
        var enabledUsers=jdbc.queryForList("SELECT email FROM app_users WHERE lower(email)=? AND enabled=true FOR SHARE",holder.toLowerCase(Locale.ROOT));
        if(enabledUsers.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Choose an enabled user as the new holder");
        holder=enabledUsers.get(0).get("email").toString();
        if(holder.equals(previous.get("holder")) && location.equals(previous.get("location")) && reference.equals(previous.get("reference")))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Change the holder, location or physical reference before saving");
        long version=input.expectedVersion()+1;
        jdbc.update("UPDATE document_custody SET holder=?,location=?,reference=?,version=?,updated_at=CURRENT_TIMESTAMP WHERE document_id=?",holder,location,reference,version,id);
        jdbc.update("INSERT INTO document_custody_transfers(id,document_id,version,from_holder,to_holder,from_location,to_location,from_reference,to_reference,note,actor) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
            UUID.randomUUID(),id,version,previous.get("holder"),holder,previous.get("location"),location,previous.get("reference"),reference,note,audit.actor());
        audit.record("DOCUMENT_CUSTODY_TRANSFERRED",id,Map.of("fromHolder",Objects.toString(previous.get("holder"),"Unassigned"),"toHolder",holder,"fromLocation",Objects.toString(previous.get("location"),"Unrecorded"),"toLocation",location,"reference",reference,"note",note,"version",version));
        return jdbc.queryForMap("SELECT * FROM document_custody WHERE document_id=?",id);
    }
    @GetMapping("/{id}/transfers") public Map<String,Object> history(@PathVariable UUID id,@RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="10") int size) {
        if(page<0 || size<1 || size>100) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid history pagination");
        if(jdbc.queryForList("SELECT id FROM documents WHERE id=?",id).isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Document not found");
        long total=jdbc.queryForObject("SELECT count(*) FROM document_custody_transfers WHERE document_id=?",Long.class,id);
        long pages=(total+size-1)/size;int current=(int)Math.min(page,Math.max(0,pages-1));
        var rows=jdbc.queryForList("SELECT * FROM document_custody_transfers WHERE document_id=? ORDER BY version DESC LIMIT ? OFFSET ?",id,size,(long)current*size);
        return Map.of("content",rows,"page",current,"size",size,"totalElements",total,"totalPages",pages);
    }
}
