package com.qpixel.edi.workspace;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.AfterEach;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import tools.jackson.databind.ObjectMapper;
import static org.mockito.Mockito.*;

class CaptureHolderTest {
    @AfterEach void cleanup() { SecurityContextHolder.clearContext(); }
    @Test void authenticatedUploaderIsStoredOnceWithoutReplacingLaterCustody() {
        var jdbc=mock(JdbcTemplate.class);var id=UUID.randomUUID();
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("operator@example.test",null,List.of(new SimpleGrantedAuthority("ROLE_OPERATOR"))));
        new AuditService(jdbc,new ObjectMapper(),mock(DocumentEvents.class)).record("CAPTURE_PAGES_ADDED",id,Map.of());
        verify(jdbc).update("UPDATE documents SET captured_by=coalesce(captured_by,?) WHERE id=?","operator@example.test",id);
        verify(jdbc,never()).update(startsWith("UPDATE document_custody"),any(Object[].class));
    }
    @Test void machineScannerDoesNotMasqueradeAsAUser() {
        var jdbc=mock(JdbcTemplate.class);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("scanner-agent",null,List.of(new SimpleGrantedAuthority("ROLE_SCANNER"))));
        new AuditService(jdbc,new ObjectMapper(),mock(DocumentEvents.class)).record("PROCESSING_QUEUED",UUID.randomUUID(),Map.of());
        verify(jdbc,never()).update(startsWith("UPDATE documents SET captured_by"),any(Object[].class));
    }
}
