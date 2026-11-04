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
    public static boolean allowed(JdbcTemplate jdbc,Authentication auth,String id) {
        String viewer=viewer(auth);
        if(viewer==null) return true;
        if(viewer.isBlank()) return false;
        return jdbc.queryForObject("SELECT count(*) FROM document_custody WHERE CAST(document_id AS VARCHAR)=? AND lower(holder)=?",Long.class,id,viewer)>0;
    }
    public static void require(JdbcTemplate jdbc,UUID id) {
        if(!allowed(jdbc,SecurityContextHolder.getContext().getAuthentication(),id.toString()))
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Document not found");
    }
}
