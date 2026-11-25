package com.qpixel.edi.workspace;
import org.springframework.web.bind.annotation.*;
import org.springframework.security.core.Authentication;
import java.util.*;
import com.qpixel.edi.auth.AccountService;
@RestController @RequestMapping("/api/v1/session")
public class SessionController {
    private final com.qpixel.edi.auth.PermissionService permissions;
    private final AccountService accounts;
    public SessionController(com.qpixel.edi.auth.PermissionService permissions,AccountService accounts) { this.permissions=permissions;this.accounts=accounts; }
    @GetMapping("/mode") public Map<String,String> mode() { return Map.of("mode", "jwt"); }
    @GetMapping public Map<String,Object> current(Authentication authentication) {
        String email=authentication.getName();
        UUID userId=accounts.find(email).orElseThrow().id();
        return Map.of("name",email,"userId",userId,"permissions",permissions.effective(authentication),"roles",authentication.getAuthorities().stream().map(org.springframework.security.core.GrantedAuthority::getAuthority)
                .filter(Objects::nonNull).filter(role -> role.startsWith("ROLE_")).distinct().sorted().toList());
    }
}
