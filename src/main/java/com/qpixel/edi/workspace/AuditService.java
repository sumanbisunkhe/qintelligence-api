package com.qpixel.edi.workspace;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;
import java.util.Map;

@Service
public class AuditService {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final DocumentEvents events;
    public AuditService(JdbcTemplate jdbc, ObjectMapper mapper, DocumentEvents events) { this.jdbc=jdbc; this.mapper=mapper;this.events=events; }
    public String actor() {
        var auth=SecurityContextHolder.getContext().getAuthentication();
        return auth==null ? "processing-worker" : "anonymousUser".equals(auth.getName()) ? "local-workspace" : auth.getName();
    }
    public void record(String action, Object id, Map<String,?> details) {
        jdbc.update("INSERT INTO audit_events(actor,action,resource_id,details) VALUES (?,?,?,?)",
            actor(),action,id.toString(),mapper.writeValueAsString(details));
        // Record the first authenticated uploader; retries and later page additions preserve it.
        if (java.util.Set.of("CAPTURE_PAGES_ADDED", "PROCESSING_QUEUED").contains(action)) {
            var auth=SecurityContextHolder.getContext().getAuthentication();
            if(auth!=null && auth.isAuthenticated() && !"anonymousUser".equals(auth.getName())
                    && auth.getAuthorities().stream().noneMatch(authority -> "ROLE_SCANNER".equals(authority.getAuthority())))
                jdbc.update("UPDATE documents SET captured_by=coalesce(captured_by,?) WHERE id=?",auth.getName(),java.util.UUID.fromString(id.toString()));
        }
        events.changed(id);
    }
}
