package com.qpixel.edi.workspace;
import org.springframework.web.bind.annotation.*;
import org.springframework.security.core.Authentication;
import java.util.*;
@RestController @RequestMapping("/api/v1/session")
public class SessionController {
    private final com.qpixel.edi.auth.PermissionService permissions;
    public SessionController(com.qpixel.edi.auth.PermissionService permissions) { this.permissions=permissions; }
    @GetMapping("/mode") public Map<String,String> mode() { return Map.of("mode", "jwt"); }
    @GetMapping public Map<String,Object> current(Authentication authentication) {
        return Map.of("name",authentication.getName(),"permissions",permissions.effective(authentication),"roles",authentication.getAuthorities().stream().map(org.springframework.security.core.GrantedAuthority::getAuthority)
                .filter(Objects::nonNull).filter(role -> role.startsWith("ROLE_")).distinct().sorted().toList());
    }
}
