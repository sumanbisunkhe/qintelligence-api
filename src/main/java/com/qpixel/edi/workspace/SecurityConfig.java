package com.qpixel.edi.workspace;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.*;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.oauth2.server.resource.authentication.*;
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;
import org.springframework.security.web.*;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

@Configuration
public class SecurityConfig {
    @Bean
    CorsConfigurationSource corsConfigurationSource(
            @Value("${app.security.frontend-origin:https://qintelligence.vercel.app,http://localhost:5173}") String frontendOrigin) {
        var configuration = new CorsConfiguration();
        configuration.setAllowedOrigins(List.of(frontendOrigin.split("\\s*,\\s*")));
        configuration.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        configuration.setAllowedHeaders(List.of("Authorization", "Content-Type", "Accept", "Origin", "ngrok-skip-browser-warning", "Idempotency-Key"));
        configuration.setAllowCredentials(true);

        var source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", configuration);
        return source;
    }

    @Bean @Order(1)
    SecurityFilterChain scannerSecurity(HttpSecurity http,@Value("${app.security.scanner-upload-token:}") String token) throws Exception {
        var filter = new OncePerRequestFilter() {
            protected void doFilterInternal(HttpServletRequest req,HttpServletResponse res,FilterChain chain) throws IOException,ServletException {
                String supplied=req.getHeader("Authorization");
                if (!token.isBlank() && supplied != null && MessageDigest.isEqual(supplied.getBytes(StandardCharsets.UTF_8),
                        ("Bearer " + token).getBytes(StandardCharsets.UTF_8))) {
                    SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("scanner-agent",null,
                            List.of(new SimpleGrantedAuthority("ROLE_SCANNER"))));
                }
                chain.doFilter(req,res);
            }
        };
        return http.securityMatcher("/api/v1/scanner/**").cors(org.springframework.security.config.Customizer.withDefaults()).csrf(c -> c.disable())
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .addFilterBefore(filter,UsernamePasswordAuthenticationFilter.class)
            .authorizeHttpRequests(a -> a.requestMatchers(org.springframework.http.HttpMethod.POST,"/api/v1/scanner/documents").hasRole("SCANNER")
                .requestMatchers(org.springframework.http.HttpMethod.GET,"/api/v1/scanner/health").hasRole("SCANNER").anyRequest().denyAll())
            .exceptionHandling(e -> e.authenticationEntryPoint((req,res,ex) -> res.sendError(401)))
            .build();
    }
    @Bean @Order(2)
    SecurityFilterChain jwtSecurity(HttpSecurity http, com.qpixel.edi.auth.PermissionService permissions) throws Exception {
        var converter=new JwtAuthenticationConverter();
        var authorities=new JwtGrantedAuthoritiesConverter(); authorities.setAuthoritiesClaimName("roles"); authorities.setAuthorityPrefix("");
        converter.setJwtGrantedAuthoritiesConverter(authorities);
        var bearer=new DefaultBearerTokenResolver();
        return http.cors(org.springframework.security.config.Customizer.withDefaults()).csrf(c -> c.disable())
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .formLogin(f -> f.disable()).httpBasic(b -> b.disable()).logout(l -> l.disable())
            .authorizeHttpRequests(a -> a.requestMatchers("/api/v1/auth/login","/api/v1/session/mode","/actuator/health","/actuator/health/**","/api/v1/shared/**").permitAll()
                .requestMatchers(org.springframework.http.HttpMethod.GET,"/api/v1/categories/active", "/api/v1/document-types/active").authenticated()
                .requestMatchers("/api/v1/auth/users", "/api/v1/users", "/api/v1/users/**")
                    .access((auth,context) -> new org.springframework.security.authorization.AuthorizationDecision(permissions.allowed(auth.get(),context.getRequest().getMethod(),context.getRequest().getServletPath())))
                .requestMatchers("/api/v1/modules", "/api/v1/modules/**", "/api/v1/permissions", "/api/v1/permissions/**", "/api/v1/roles", "/api/v1/roles/**", "/api/v1/categories", "/api/v1/categories/**", "/api/v1/document-types", "/api/v1/document-types/**").access((auth,context) -> new org.springframework.security.authorization.AuthorizationDecision(permissions.allowed(auth.get(),context.getRequest().getMethod(),context.getRequest().getServletPath())))
                .requestMatchers(org.springframework.http.HttpMethod.POST, "/api/v1/scanner-pairing/credential")
                    .access((auth,context) -> new org.springframework.security.authorization.AuthorizationDecision(
                        permissions.has(auth.get(),"documents.capture") && permissions.has(auth.get(),"documents.edit")))
                .requestMatchers("/api/v1/scanner-pairing", "/api/v1/scanner-pairing/**").hasRole("ADMIN")
                .requestMatchers(org.springframework.http.HttpMethod.PUT, "/api/v1/scan-settings").hasRole("ADMIN")
                .requestMatchers(org.springframework.http.HttpMethod.POST, "/api/v1/file-folders/*/scans")
                    .access((auth,context) -> new org.springframework.security.authorization.AuthorizationDecision(
                        permissions.has(auth.get(),"documents.capture") && permissions.has(auth.get(),"documents.edit")))
                .requestMatchers("/api/v1/file-folders", "/api/v1/file-folders/**")
                    .access((auth,context) -> new org.springframework.security.authorization.AuthorizationDecision(permissions.allowed(auth.get(),context.getRequest().getMethod(),context.getRequest().getServletPath())))
                .requestMatchers("/api/v1/documents", "/api/v1/documents/**", "/api/v1/captures", "/api/v1/captures/**", "/api/v1/records", "/api/v1/records/**")
                    .access((auth,context) -> new org.springframework.security.authorization.AuthorizationDecision(permissions.allowed(auth.get(),context.getRequest().getMethod(),context.getRequest().getServletPath())))
                .anyRequest().authenticated())
            .oauth2ResourceServer(o -> o.bearerTokenResolver(req -> {
                String token=bearer.resolve(req);
                // GET-only cookie support for page images, PDFs and SSE. Mutations require an explicit bearer header.
                if (token == null && "GET".equals(req.getMethod()) && req.getCookies()!=null)
                    for (var cookie:req.getCookies()) if ("qscan_access".equals(cookie.getName())) return cookie.getValue();
                return token;
            }).jwt(j -> j.jwtAuthenticationConverter(converter)))
            .headers(h -> h.contentSecurityPolicy(c -> c.policyDirectives("default-src 'none'; frame-ancestors 'self'"))
                .frameOptions(f -> f.sameOrigin()))
            .build();
    }
}
