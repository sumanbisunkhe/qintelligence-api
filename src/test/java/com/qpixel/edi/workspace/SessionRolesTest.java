package com.qpixel.edi.workspace;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import static org.junit.jupiter.api.Assertions.assertEquals;

class SessionRolesTest {
    @Test void exposesRoleNamesAndOmitsAuthenticationFactors() {
        GrantedAuthority factor=()->"FACTOR_BEARER";
        GrantedAuthority custom=new GrantedAuthority() {
            public String getAuthority() { return "ROLE_ADMIN"; }
            public String toString() { return "Decorated authority"; }
        };
        var auth=new UsernamePasswordAuthenticationToken("admin@example.com","",List.of(factor,custom,new SimpleGrantedAuthority("ROLE_ADMIN"),new SimpleGrantedAuthority("ROLE_MANAGER")));
        var response=new SessionController(org.mockito.Mockito.mock(com.qpixel.edi.auth.PermissionService.class)).current(auth);
        assertEquals(List.of("ROLE_ADMIN","ROLE_MANAGER"),response.get("roles"));
    }
}
