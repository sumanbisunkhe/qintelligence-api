package com.qpixel.edi.auth;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import static org.mockito.Mockito.*;

class SeedAccountsTest {
    @Test void createsMissingAccountsWithOnlyTheirOwnRole() {
        var accounts = mock(AccountService.class);
        when(accounts.find(anyString())).thenReturn(Optional.empty());
        new SeedAccounts(accounts).run(null);
        for (String role : List.of("OPERATOR", "REVIEWER", "SUPERVISOR", "APPROVER", "ADMIN")) {
            verify(accounts).create(role.toLowerCase(java.util.Locale.ROOT) + "@gmail.com",
                    "password1234567", List.of("ROLE_" + role));
        }
    }

    @Test void preservesExistingAccountsOnEveryStartup() {
        var accounts = mock(AccountService.class);
        when(accounts.find(anyString())).thenReturn(Optional.of(mock(AccountService.Account.class)));
        var seeder = new SeedAccounts(accounts);
        seeder.run(null);
        seeder.run(null);
        verify(accounts, never()).create(anyString(), anyString(), anyList());
        verify(accounts, never()).update(any(), anyString(), anyString(), anyList(), anyBoolean());
    }
}
