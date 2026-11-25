package com.qpixel.edi.auth;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Visibility is independent of action permissions: only operational roles see every record. */
public final class DocumentAccess {
    private DocumentAccess() {}
    public static String viewer(Authentication auth) {
        if(auth==null || !auth.isAuthenticated()) return "";
        if(auth.getAuthorities().stream().anyMatch(a -> Set.of("ROLE_ADMIN","ROLE_SUPERVISOR","ROLE_OPERATOR").contains(a.getAuthority()))) return null;
        return auth.getName().toLowerCase(Locale.ROOT);
    }
    public static String viewer() { return viewer(SecurityContextHolder.getContext().getAuthentication()); }
    public static boolean restrictForwarded(Authentication auth) {
        if(auth==null || !auth.isAuthenticated()) return false;
        var roles=auth.getAuthorities().stream().map(role -> role.getAuthority()).toList();
        return roles.contains("ROLE_OPERATOR") && !roles.contains("ROLE_ADMIN") && !roles.contains("ROLE_SUPERVISOR");
    }
    public static boolean restrictForwarded() {
        return restrictForwarded(SecurityContextHolder.getContext().getAuthentication());
    }
    public static String forwardedFilter() {
        return restrictForwarded() ? " AND d.forwarded_for_review=false" : "";
    }
    public static boolean allowed(JdbcTemplate jdbc,Authentication auth,String id) {
        String viewer=viewer(auth);
        if(viewer==null) return !restrictForwarded(auth) || jdbc.queryForObject(
                "SELECT count(*) FROM documents d WHERE CAST(d.id AS VARCHAR)=? AND d.forwarded_for_review=false",Long.class,id)>0;
        if(viewer.isBlank()) return false;
        return jdbc.queryForObject("SELECT count(*) FROM documents d WHERE CAST(d.id AS VARCHAR)=? AND " + VISIBLE_DOCUMENT,Long.class,id,viewer,viewer,viewer)>0;
    }

    /** Visibility predicate for queries with a documents row aliased as d. */
    public static final String VISIBLE_DOCUMENT = """
            (EXISTS (SELECT 1 FROM document_custody c WHERE c.document_id=d.id AND lower(c.holder)=?)
             OR (d.review_state='PENDING_APPROVAL' AND (lower(d.approval_submitted_by)=?
                 OR EXISTS (SELECT 1 FROM app_users u WHERE u.id=d.approver_user_id AND lower(u.email)=? AND u.enabled=true))))
            """;

    public static void require(JdbcTemplate jdbc,UUID id) {
        if(!allowed(jdbc,SecurityContextHolder.getContext().getAuthentication(),id.toString()))
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Document not found");
    }
}
