package com.qpixel.edi.workspace;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;
import org.springframework.mock.web.*;
import org.springframework.security.web.FilterChainProxy;
import static org.junit.jupiter.api.Assertions.*;
@SpringBootTest
@TestPropertySource(properties={
 "app.auth.jwt-secret=dGVzdC1vbmx5LWp3dC1zaWduaW5nLWtleS0zMi1ieXRlcy1taW5pbXVt",
 "spring.datasource.url=jdbc:h2:mem:scanner-security;DB_CLOSE_DELAY=-1",
 "spring.datasource.driver-class-name=org.h2.Driver", "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
 "spring.sql.init.mode=never", "spring.jpa.hibernate.ddl-auto=create-drop", "spring.session.jdbc.initialize-schema=always",
 "app.jobs.enabled=false", "app.security.local-password=test-only-password-123456",
 "app.security.scanner-upload-token=test-scanner-upload-token-1234567890"
})
class ScannerSecurityTest {
    @Autowired FilterChainProxy filters;
    private int request(String method, String path, String token) throws Exception {
        var req = new MockHttpServletRequest(method, path); req.setServletPath(path);
        if(token != null) req.addHeader("Authorization", "Bearer " + token);
        var res = new MockHttpServletResponse(); filters.doFilter(req, res, new MockFilterChain());
        return res.getStatus();
    }
    @Test void scannerRequiresCorrectUploadCredential() throws Exception {
        assertEquals(401, request("POST", "/api/v1/scanner/documents", null));
        assertEquals(401, request("POST", "/api/v1/scanner/documents", "wrong-token"));
        assertEquals(200, request("POST", "/api/v1/scanner/documents", "test-scanner-upload-token-1234567890"));
    }
    @Test void scannerCredentialCannotAccessWorkspace() throws Exception {
        String token="test-scanner-upload-token-1234567890";
        assertEquals(200, request("GET", "/api/v1/scanner/health", token));
        assertEquals(403, request("GET", "/api/v1/scanner/documents", token));
        assertEquals(401, request("GET", "/api/v1/documents", token));
        assertEquals(401, request("GET", "/api/v1/documents", null));
    }
}
