package com.qpixel.edi.auth;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;

@Service
public class PermissionService {
    private final JdbcTemplate jdbc;
    public PermissionService(JdbcTemplate jdbc) { this.jdbc=jdbc; }
    public List<String> effective(Authentication auth) {
        if(auth==null || !auth.isAuthenticated()) return List.of();
        var roles=auth.getAuthorities().stream().map(a->a.getAuthority()).filter(Objects::nonNull).filter(a->a.startsWith("ROLE_")).distinct().toList();
        if(roles.isEmpty()) return List.of();
        String placeholders=String.join(",",Collections.nCopies(roles.size(),"?"));
        var granted=jdbc.query("SELECT DISTINCT p.code FROM app_permissions p JOIN role_permissions rp ON rp.permission_code=p.code JOIN app_roles r ON r.id=rp.role_id WHERE r.is_active=true AND r.code IN ("+placeholders+") ORDER BY p.code",(rs,n)->rs.getString(1),roles.toArray());
        if(!roles.contains("ROLE_OPERATOR")) return granted;
        return granted.stream().filter(code -> !Set.of("documents.review","documents.audit").contains(code)).toList();
    }
    public boolean has(Authentication auth,String code) { return effective(auth).contains(code); }
    public boolean allowed(Authentication auth,String method,String path) {
        String code=required(method,path);
        if(code==null) return false;
        var granted=effective(auth);
        if(!visible(auth,path)) return false;
        if(path.equals("/api/v1/users/reviewers") || path.endsWith("/lifecycle/submit-review"))
            return granted.contains(code) && auth.getAuthorities().stream().anyMatch(role -> role.getAuthority().equals("ROLE_OPERATOR"));
        // Read-only catalogs support permission assignment and user/permission forms.
        boolean read=method.equals("GET") || method.equals("HEAD");
        if(read && Set.of("/api/v1/roles","/api/v1/permissions","/api/v1/modules").contains(path) && granted.contains("permissions.assign")) return true;
        if(read && path.equals("/api/v1/roles") && (granted.contains("users.create") || granted.contains("users.edit") || granted.contains("users.view_all"))) return true;
        if(read && path.equals("/api/v1/modules") && (granted.contains("permissions.create") || granted.contains("permissions.edit"))) return true;
        if(path.matches("/api/v1/documents/[^/]+/pages/[^/]+/review") && method.equals("PUT")) return granted.contains("documents.edit") || granted.contains("documents.review");
        if(path.matches("/api/v1/documents/[^/]+/lifecycle/approval/pages/[^/]+") && method.equals("PUT")) return granted.contains("documents.review");
        return granted.contains(code) || switch(code) {
            case "documents.view" -> granted.contains("documents.view_all");
            case "records.view" -> granted.contains("records.view_all");
            case "records.history" -> granted.contains("records.history_all");
            default -> false;
        };
    }
    private boolean visible(Authentication auth,String path) {
        var capture=java.util.regex.Pattern.compile("^/api/v1/captures/([^/]+)(?:/.*)?$").matcher(path);
        if(capture.matches() && !capture.group(1).equals("existing")) {
            if(DocumentAccess.viewer(auth)==null) return DocumentAccess.allowed(jdbc,auth,capture.group(1));
            String id=capture.group(1);
            return DocumentAccess.allowed(jdbc,auth,id) || jdbc.queryForObject("SELECT count(*) FROM documents d WHERE CAST(d.id AS VARCHAR)=? AND d.capture_state='OPEN' AND EXISTS (SELECT 1 FROM audit_events a WHERE a.resource_id=CAST(d.id AS VARCHAR) AND a.action='CAPTURE_STARTED' AND lower(a.actor)=?)",Long.class,id,DocumentAccess.viewer(auth))>0;
        }
        var direct=java.util.regex.Pattern.compile("^/api/v1/(documents|records)/([^/]+)(?:/.*)?$").matcher(path);
        if(direct.matches()) {
            String id=direct.group(2);
            if(id.equals("events") || id.equals("holders")) return true;
            if(id.equals("claims")) {
                String[] parts=path.split("/");
                if(parts.length<6) return false;
                String claimId=parts[5];
                if(DocumentAccess.restrictForwarded(auth)) return jdbc.queryForObject(
                        "SELECT count(*) FROM documents d WHERE d.claim_id=? AND d.forwarded_for_review=true",Long.class,claimId)==0;
                if(DocumentAccess.viewer(auth)==null) return true;
                // Legacy aggregate endpoints must never expose a mixture of assigned and unassigned chunks.
                return jdbc.queryForObject("SELECT count(*) FROM documents d WHERE d.claim_id=? AND NOT EXISTS (SELECT 1 FROM document_custody c WHERE c.document_id=d.id AND lower(c.holder)=?)",Long.class,claimId,DocumentAccess.viewer(auth))==0;
            }
            return DocumentAccess.allowed(jdbc,auth,id);
        }
        return true;
    }
    public static String required(String method,String path) {
        boolean read=method.equals("GET") || method.equals("HEAD");
        if(read && path.equals("/api/v1/users/reviewers")) return "records.transfer";
        if(method.equals("POST") && path.matches("/api/v1/documents/[^/]+/lifecycle/submit-review")) return "records.transfer";
        if(read && path.equals("/api/v1/users/approvers")) return "documents.review";
        if(read && path.matches("/api/v1/documents/[^/]+/lifecycle/approval-assignment")) return "documents.view";
        if(path.equals("/api/v1/auth/users")) return method.equals("POST") ? "users.create" : null;
        if(path.matches("/api/v1/roles/[^/]+/permissions")) return read || method.equals("PUT") ? "permissions.assign" : null;
        for(String resource:List.of("users","categories","document-types","roles","permissions","modules")) {
            String root="/api/v1/"+resource, prefix=resource.replace('-','_');
            if(path.equals(root) || path.startsWith(root+"/")) {
                if(read) return path.equals(root) || path.equals(root+"/search") ? prefix+".view_all" : prefix+".view";
                if(method.equals("POST") && path.equals(root)) return prefix+".create";
                if(method.equals("PUT") && path.matches(root+"/[^/]+")) return prefix+".edit";
                if(method.equals("DELETE") && path.matches(root+"/[^/]+")) return prefix+".delete";
                return null;
            }
        }
        if(read && path.equals("/api/v1/records/holders")) return "records.transfer";
        if(read && path.matches("/api/v1/records/[^/]+/transfers")) return "records.history";
        if(path.startsWith("/api/v1/records")) return read ? "records.view" : method.equals("PUT") && path.endsWith("/custody") ? "records.transfer" : null;
        if(path.equals("/api/v1/file-folders") || path.startsWith("/api/v1/file-folders/")) {
            if(read) return "documents.view";
            if(method.equals("POST") && path.matches("/api/v1/file-folders/[^/]+/(documents|existing-documents)")) return "documents.edit";
            if((method.equals("PUT") || method.equals("DELETE")) && path.matches("/api/v1/file-folders/[^/]+(?:/documents/[^/]+)?")) return "documents.edit";
            if(method.equals("POST") && path.equals("/api/v1/file-folders")) return "documents.edit";
            return null;
        }
        if(path.equals("/api/v1/captures") || path.startsWith("/api/v1/captures/")) return "documents.capture";
        if(path.equals("/api/v1/documents") || path.startsWith("/api/v1/documents/")) {
            if(read) {
                if(path.matches(".*/(history|versions)(/.*)?") || path.endsWith("/exchange")) return "documents.audit";
                if(path.endsWith("/lifecycle/approval-assignment")) return "documents.view";
                if(path.matches(".*/(original|searchable|text)$")) return "documents.download";
                if(path.endsWith("/shares")) return "documents.edit";
                return "documents.view";
            }
            if(method.equals("DELETE") && !path.contains("/shares/")) return "documents.archive";
            if(path.contains("/shares")) return "documents.edit";
            if(path.endsWith("/lifecycle/approval")) return "documents.review";
            if(path.matches(".*/lifecycle/approval/pages/[^/]+")) return "documents.review";
            if(path.endsWith("/lifecycle/submit-approval")) return "documents.review";
            if(path.endsWith("/lifecycle/undo-approval")) return "documents.review";
            if(path.contains("/lifecycle/")) return "documents.edit";
            if(path.endsWith("/exchange")) return "documents.download";
            if(path.endsWith("/complete")) return "documents.review";
            if(path.endsWith("/review") || path.matches(".*/pages/[^/]+/category$")) return "documents.edit";
            if(path.endsWith("/retry")) return "documents.edit";
            if(path.endsWith("/name")) return "documents.rename";
            if(method.equals("POST") && path.equals("/api/v1/documents")) return "documents.capture";
        }
        return null;
    }
}
