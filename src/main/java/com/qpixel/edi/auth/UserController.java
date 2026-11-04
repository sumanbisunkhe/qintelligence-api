package com.qpixel.edi.auth;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.HttpStatus;
import com.qpixel.edi.workspace.AuditService;

@RestController @RequestMapping("/api/v1/users")
public class UserController {
    public record User(UUID id,String email,List<String> roles,boolean enabled) {}
    public record Update(@NotBlank @Email @Size(max=254) String email,@Size(max=72) String password,
                         @NotEmpty List<String> roles,@NotNull Boolean enabled) {}
    private final AccountService accounts;
    private final AuditService audit;
    public UserController(AccountService accounts,AuditService audit) { this.accounts=accounts;this.audit=audit; }
    private User view(AccountService.Account account) { return new User(account.id(),account.email(),account.roles(),account.enabled()); }
    @GetMapping public List<User> list(@RequestParam(defaultValue="") @Size(max=254) String q,
                                      @RequestParam(defaultValue="0") @Min(0) int page) {
        return accounts.list(q,page).stream().map(this::view).toList();
    }
    public record UserPage(List<User> content,long totalElements,int totalPages,int page,int size) {}
    @GetMapping("/search") public UserPage search(@RequestParam(defaultValue="") String q,
            @RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="10") int size,
            @RequestParam(required=false) String role,@RequestParam(required=false) Boolean enabled) {
        var result=accounts.search(q,page,size,role,enabled);
        return new UserPage(result.content().stream().map(this::view).toList(),result.totalElements(),result.totalPages(),page,size);
    }
    @GetMapping("/{id}") public User get(@PathVariable UUID id) { return view(accounts.get(id)); }
    @org.springframework.transaction.annotation.Transactional
    @PostMapping @ResponseStatus(HttpStatus.CREATED)
    public User create(@Valid @RequestBody AuthController.NewAccount input) {
        var account=accounts.create(input.email(),input.password(),input.roles());
        audit.record("USER_CREATED",account.id(),Map.of("email",account.email())); return view(account);
    }
    @org.springframework.transaction.annotation.Transactional
    @PutMapping("/{id}") public User update(@PathVariable UUID id,@Valid @RequestBody Update input) {
        var account=accounts.update(id,input.email(),input.password(),input.roles(),input.enabled());
        audit.record("USER_UPDATED",id,Map.of("email",account.email(),"enabled",account.enabled()));return view(account);
    }
    @org.springframework.transaction.annotation.Transactional
    @DeleteMapping("/{id}") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable UUID id) { accounts.delete(id);audit.record("USER_DELETED",id,Map.of()); }
}
