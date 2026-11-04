package com.qpixel.edi.auth;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import javax.crypto.spec.SecretKeySpec;
import java.util.Base64;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.*;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;

@Configuration
public class JwtConfiguration {
    @Bean SecretKeySpec jwtKey(@Value("${app.auth.jwt-secret:}") String secret) {
        byte[] bytes;
        try { bytes = Base64.getDecoder().decode(secret); }
        catch (IllegalArgumentException e) { throw new IllegalStateException("JWT_SECRET must be base64 encoded"); }
        if (bytes.length < 32) throw new IllegalStateException("Set JWT_SECRET to at least 32 random bytes encoded as base64");
        return new SecretKeySpec(bytes, "HmacSHA256");
    }
    @Bean JwtEncoder jwtEncoder(SecretKeySpec key) { return new NimbusJwtEncoder(new ImmutableSecret<>(key)); }
    @Bean JwtDecoder jwtDecoder(SecretKeySpec key, @Value("${app.auth.issuer:qscan}") String issuer, AccountService accounts) {
        var decoder = NimbusJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS256).build();
        decoder.setJwtValidator(new org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefaultWithIssuer(issuer), jwt -> {
                    try {
                        String uid=jwt.getClaimAsString("uid");
                        if (uid==null) throw new IllegalArgumentException("Missing user identity");
                        var account=accounts.get(java.util.UUID.fromString(uid));
                        Number version=jwt.getClaim("ver");
                        if (account.enabled() && account.email().equals(jwt.getSubject()) && version!=null && account.version()==version.intValue())
                            return org.springframework.security.oauth2.core.OAuth2TokenValidatorResult.success();
                    } catch (org.springframework.web.server.ResponseStatusException | IllegalArgumentException ignored) {}
                    return org.springframework.security.oauth2.core.OAuth2TokenValidatorResult.failure(
                            new org.springframework.security.oauth2.core.OAuth2Error("invalid_token","Account changed or unavailable",null));
                }));
        return decoder;
    }
    @Bean PasswordEncoder passwordEncoder() { return new BCryptPasswordEncoder(12); }
}
