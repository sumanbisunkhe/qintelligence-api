package com.qpixel.edi.auth;

import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;

@Service
public class AccountService {
    public static final Set<String> ROLES = Set.of("ROLE_ADMIN", "ROLE_OPERATOR", "ROLE_REVIEWER", "ROLE_SUPERVISOR", "ROLE_APPROVER");
    public record Account(UUID id, String email, List<String> roles, String hash, boolean enabled, int version) {}
    private final JdbcTemplate jdbc;
    private final PasswordEncoder encoder;
    private final String dummy;
    public AccountService(JdbcTemplate jdbc, PasswordEncoder encoder) {
        this.jdbc=jdbc; this.encoder=encoder; dummy=encoder.encode(UUID.randomUUID().toString());
    }
    public Optional<Account> find(String email) {
        return jdbc.query("SELECT id,email,roles,password_hash,enabled,token_version FROM app_users WHERE email=?", (rs,n) ->
                new Account(rs.getObject("id",UUID.class),rs.getString("email"),parseRoles(rs.getString("roles")),
                        rs.getString("password_hash"),rs.getBoolean("enabled"),rs.getInt("token_version")), normalize(email)).stream().findFirst();
    }
    public Account authenticate(String email, String password) {
        if (password.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 72)
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Invalid email or password");
        var account=find(email);
        boolean matches=encoder.matches(password,account.map(Account::hash).orElse(dummy));
        if (account.isEmpty() || !matches || !account.get().enabled())
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Invalid email or password");
        return account.get();
    }
    @org.springframework.transaction.annotation.Transactional
    public Account create(String email, String password, List<String> roles) {
        if (password.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 72)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Password exceeds 72 UTF-8 bytes");
        validateRoles(roles);
        var account = new Account(UUID.randomUUID(),normalize(email),List.copyOf(new LinkedHashSet<>(roles)),encoder.encode(password),true,0);
        try { jdbc.update("INSERT INTO app_users(id,email,password_hash,roles) VALUES (?,?,?,?)",
                account.id(),account.email(),account.hash(),String.join(",",account.roles())); }
        catch (DuplicateKeyException e) { throw new ResponseStatusException(HttpStatus.CONFLICT,"Account already exists"); }
        return account;
    }
    public Account get(UUID id) {
        return jdbc.query("SELECT id,email,roles,password_hash,enabled,token_version FROM app_users WHERE id=?", (rs,n) ->
                new Account(rs.getObject("id",UUID.class),rs.getString("email"),parseRoles(rs.getString("roles")),
                        rs.getString("password_hash"),rs.getBoolean("enabled"),rs.getInt("token_version")),id).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,"User not found"));
    }
    public List<Account> list(String query,int page) {
        return jdbc.query("SELECT id,email,roles,password_hash,enabled,token_version FROM app_users WHERE email LIKE ? ORDER BY email LIMIT 50 OFFSET ?", (rs,n) ->
                new Account(rs.getObject("id",UUID.class),rs.getString("email"),parseRoles(rs.getString("roles")),
                        rs.getString("password_hash"),rs.getBoolean("enabled"),rs.getInt("token_version")),"%"+normalize(query)+"%",page*50L);
    }
    public record AccountPage(List<Account> content,long totalElements,int totalPages) {}
    public AccountPage search(String query,int page,int size,String role,Boolean enabled) {
        if(page<0 || size<1 || size>100 || query.length()>254 || role!=null && !role.matches("ROLE_[A-Z][A-Z0-9_]{0,58}"))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid user filters");
        String where=" FROM app_users WHERE lower(email) LIKE ?";
        var args=new ArrayList<Object>();args.add("%"+normalize(query)+"%");
        if(role!=null) { where+=" AND position(? in (',' || replace(roles,' ','') || ','))>0";args.add(","+role+","); }
        if(enabled!=null) { where+=" AND enabled=?";args.add(enabled); }
        long total=jdbc.queryForObject("SELECT count(*)"+where,Long.class,args.toArray());
        args.add(size);args.add((long)page*size);
        var items=jdbc.query("SELECT id,email,roles,password_hash,enabled,token_version"+where+" ORDER BY email,id LIMIT ? OFFSET ?",(rs,n)->
            new Account(rs.getObject("id",UUID.class),rs.getString("email"),parseRoles(rs.getString("roles")),rs.getString("password_hash"),rs.getBoolean("enabled"),rs.getInt("token_version")),args.toArray());
        return new AccountPage(items,total,(int)Math.ceil((double)total/size));
    }
    @org.springframework.transaction.annotation.Transactional
    public Account update(UUID id,String email,String password,List<String> roles,boolean enabled) {
        lockAccessRoles(); validateRoles(roles);
        lockUsers(); var old=get(id); guardAccessManager(old,roles,enabled);
        String hash=old.hash();
        if (password!=null && !password.isEmpty()) {
            if (password.length()<12 || password.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>72)
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Password must contain at least 12 characters and at most 72 UTF-8 bytes");
            hash=encoder.encode(password);
        }
        try { jdbc.update("UPDATE app_users SET email=?,password_hash=?,roles=?,enabled=?,token_version=token_version+1 WHERE id=?",
                normalize(email),hash,String.join(",",new LinkedHashSet<>(roles)),enabled,id); }
        catch (DuplicateKeyException e) { throw new ResponseStatusException(HttpStatus.CONFLICT,"Account already exists"); }
        return get(id);
    }
    @org.springframework.transaction.annotation.Transactional
    public void delete(UUID id) {
        lockAccessRoles(); lockUsers(); guardAccessManager(get(id),List.of(),false); jdbc.update("DELETE FROM app_users WHERE id=?",id);
    }
    private void lockUsers() { jdbc.queryForList("SELECT id FROM app_users ORDER BY id FOR UPDATE"); }
    private void lockAccessRoles() { jdbc.queryForList("SELECT id FROM app_roles ORDER BY id FOR UPDATE"); }
    private boolean managesAccess(List<String> roles) {
        if(roles.isEmpty()) return false;
        String placeholders=String.join(",",Collections.nCopies(roles.size(),"?"));
        return jdbc.queryForObject("SELECT count(*) FROM app_roles r JOIN role_permissions rp ON rp.role_id=r.id WHERE r.is_active=true AND rp.permission_code='permissions.assign' AND r.code IN ("+placeholders+")",Long.class,roles.toArray())>0;
    }
    private void guardAccessManager(Account old,List<String> nextRoles,boolean enabled) {
        if(!old.enabled() || !managesAccess(old.roles()) || enabled && managesAccess(nextRoles)) return;
        long managers=jdbc.queryForObject("SELECT count(DISTINCT u.id) FROM app_users u JOIN app_roles r ON position(',' || r.code || ',' in ',' || replace(u.roles,' ','') || ',')>0 JOIN role_permissions rp ON rp.role_id=r.id WHERE u.enabled=true AND r.is_active=true AND u.id<>? AND rp.permission_code='permissions.assign'",Long.class,old.id());
        if(managers==0) throw new ResponseStatusException(HttpStatus.CONFLICT,"Keep at least one enabled user with access-control management permission");
    }
    private void validateRoles(List<String> roles) {
        if(roles==null || roles.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Select at least one role");
        for(String role:new HashSet<>(roles)) {
            var active=jdbc.queryForList("SELECT code FROM app_roles WHERE code=? AND is_active=true FOR SHARE",role);
            if(active.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Unknown or inactive role: "+role);
        }
    }
    static List<String> parseRoles(String value) {
        if(value==null || value.isBlank()) return List.of();
        return Arrays.stream(value.split(",")).map(String::strip).filter(role -> role.matches("ROLE_[A-Z][A-Z0-9_]{0,58}")).distinct().toList();
    }
    public static String normalize(String email) { return email.strip().toLowerCase(Locale.ROOT); }
}
