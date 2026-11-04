package com.qpixel.edi.workspace;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.stereotype.Component;
import java.io.IOException;
import java.util.Map;
@Component
public class AccessAuditFilter extends OncePerRequestFilter {
    private final AuditService audit;
    public AccessAuditFilter(AuditService audit){this.audit=audit;}
    @Override protected void doFilterInternal(HttpServletRequest request,HttpServletResponse response,FilterChain chain) throws ServletException,IOException {
        chain.doFilter(request,response);
        String path=request.getRequestURI();
        if(request.getMethod().equals("GET") && response.getStatus()==200 && path.matches("/api/v1/documents/[0-9a-f-]{36}/(original|searchable|text|extracted|layout|versions/.*)")) {
            audit.record("DOCUMENT_READ",path.split("/")[4],Map.of("endpoint",path.substring(path.lastIndexOf('/')+1)));
        }
    }
}
