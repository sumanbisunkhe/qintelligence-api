package com.qpixel.edi.auth;

import java.util.List;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

@Component
@Order(0)
public class SeedAccounts implements ApplicationRunner {
    private final AccountService accounts;

    public SeedAccounts(AccountService accounts) {
        this.accounts = accounts;
    }

    @Override
    public void run(ApplicationArguments args) {
        for (String role : List.of("OPERATOR", "REVIEWER", "SUPERVISOR", "APPROVER", "ADMIN")) {
            String email = role.toLowerCase(java.util.Locale.ROOT) + "@gmail.com";
            if (accounts.find(email).isEmpty()) {
                accounts.create(email, "password1234567", List.of("ROLE_" + role));
            }
        }
    }
}
