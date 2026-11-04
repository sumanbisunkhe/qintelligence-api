package com.qpixel.edi.auth;

import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.ResponseCookie;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;

@RestController @RequestMapping("/api/v1/auth")
public class AuthController {
    public record Login(@NotBlank @Email @Size(max=254) String email, @NotBlank @Size(max=72) String password) {}
    public record NewAccount(@NotBlank @Email @Size(max=254) String email,
                             @NotBlank @Size(min=12,max=72) String password, @NotEmpty List<String> roles) {}
    private record Attempts(int count,long since) {}
    private final java.util.concurrent.ConcurrentHashMap<String,Attempts> failures = new java.util.concurrent.ConcurrentHashMap<>();
    private final AccountService accounts;
    private final JwtEncoder encoder;
    private final String issuer;
    private final int minutes;
    private final boolean secure;
    public AuthController(AccountService accounts, JwtEncoder encoder, @Value("${app.auth.issuer:qscan}") String issuer,
            @Value("${app.auth.token-minutes:1440}") int minutes, @Value("${app.auth.secure-cookie:false}") boolean secure) {
        this.accounts=accounts;this.encoder=encoder;this.issuer=issuer;this.minutes=minutes;this.secure=secure;
    }
    @PostMapping("/login") public Map<String,Object> login(@Valid @RequestBody Login input, HttpServletRequest request, HttpServletResponse response) {
        String address=request.getRemoteAddr(); long time=System.currentTimeMillis();
        failures.entrySet().removeIf(e -> time-e.getValue().since() >= 900000);
        var attempt=failures.get(address);
        if (failures.size() >= 10000 || attempt != null && attempt.count() >= 10)
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.TOO_MANY_REQUESTS,"Too many login attempts; try again later");
        AccountService.Account account;
        try { account=accounts.authenticate(input.email(),input.password()); failures.remove(address); }
        catch (org.springframework.web.server.ResponseStatusException e) {
            failures.compute(address,(key,value) -> new Attempts(value==null ? 1 : value.count()+1,value==null ? time : value.since()));
            throw e;
        }
        var now=Instant.now();
        var claims=JwtClaimsSet.builder().issuer(issuer).subject(account.email()).issuedAt(now)
                .expiresAt(now.plusSeconds(minutes*60L)).id(UUID.randomUUID().toString()).claim("roles",account.roles()).claim("uid",account.id().toString()).claim("ver",account.version()).build();
        String token=encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(),claims)).getTokenValue();
        response.addHeader("Set-Cookie",cookie(token,minutes*60L));
        response.setHeader("Cache-Control","no-store");
        return Map.of("accessToken",token,"tokenType","Bearer","expiresIn",minutes*60,"user",Map.of("name",account.email(),"roles",account.roles()));
    }
    @PostMapping("/users") public Map<String,Object> create(@Valid @RequestBody NewAccount input) {
        var account=accounts.create(input.email(),input.password(),input.roles());
        return Map.of("id",account.id(),"email",account.email(),"roles",account.roles());
    }
    @PostMapping("/logout") public void logout(HttpServletResponse response) {
        response.addHeader("Set-Cookie",cookie("",0)); response.setStatus(204);
    }
    private String cookie(String token,long seconds) {
        return ResponseCookie.from("qscan_access",token).httpOnly(true).secure(secure).sameSite("Strict").path("/api/v1").maxAge(seconds).build().toString();
    }
}
