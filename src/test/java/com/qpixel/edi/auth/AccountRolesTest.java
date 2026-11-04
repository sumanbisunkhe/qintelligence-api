package com.qpixel.edi.auth;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.assertEquals;

class AccountRolesTest {
    @Test void trimsStoredRolesAndRetainsCustomAuthorities() {
        assertEquals(List.of("ROLE_ADMIN","ROLE_OPERATOR","ROLE_UNKNOWN"),AccountService.parseRoles(" ROLE_ADMIN , ROLE_OPERATOR,ROLE_ADMIN,ADMIN,ROLE_UNKNOWN"));
        assertEquals(List.of(),AccountService.parseRoles(null));
        assertEquals(List.of(),AccountService.parseRoles(" "));
    }
}
