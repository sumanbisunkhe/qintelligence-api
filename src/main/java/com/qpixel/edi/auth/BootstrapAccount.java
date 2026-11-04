package com.qpixel.edi.auth;

import java.util.List;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.ApplicationArguments;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Value;

@Component
public class BootstrapAccount implements ApplicationRunner {
    private final AccountService accounts;
    private final String email,password;
    public BootstrapAccount(AccountService accounts,@Value("${app.auth.bootstrap-email:}") String email,
            @Value("${app.auth.bootstrap-password:}") String password) { this.accounts=accounts;this.email=email;this.password=password; }
    public void run(ApplicationArguments args) {
        if (password.isBlank()) return;
        if (!email.matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]+") || password.length()<12 || password.length()>72)
            throw new IllegalStateException("Bootstrap requires a valid email and a password of 12–72 characters");
        if (accounts.find(email).isEmpty()) accounts.create(email,password,List.copyOf(AccountService.ROLES));
    }
}
