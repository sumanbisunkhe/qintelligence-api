package com.qpixel.edi.auth;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;

class AccessManagerAccountTest {
    @Test void protectsLastAccessManagerRegardlessOfRoleName() {
        var jdbc=new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1"));
        jdbc.execute("CREATE TABLE app_roles(id uuid PRIMARY KEY,code varchar,is_active boolean)");
        jdbc.execute("CREATE TABLE role_permissions(role_id uuid,permission_code varchar)");
        jdbc.execute("CREATE TABLE app_users(id uuid PRIMARY KEY,email varchar,roles varchar,password_hash varchar,enabled boolean,token_version int)");
        var role=UUID.randomUUID();var alternateRole=UUID.randomUUID();var user=UUID.randomUUID();var alternateUser=UUID.randomUUID();
        jdbc.update("INSERT INTO app_roles VALUES (?,'ROLE_MANAGER',true)",role);
        jdbc.update("INSERT INTO app_roles VALUES (?,'ROLE_APPROVER',true)",alternateRole);
        jdbc.update("INSERT INTO role_permissions VALUES (?,'permissions.assign')",role);
        jdbc.update("INSERT INTO app_users VALUES (?,'manager@example.com','ROLE_MANAGER','hash',true,0)",user);
        jdbc.update("INSERT INTO app_users VALUES (?,'approver@example.com','ROLE_APPROVER','hash',true,0)",alternateUser);
        var encoder=new PasswordEncoder() { public String encode(CharSequence value) {return value.toString();} public boolean matches(CharSequence raw,String encoded) {return raw.toString().equals(encoded);} };
        var service=new AccountService(jdbc,encoder);
        assertThrows(ResponseStatusException.class,()->service.delete(user));
        jdbc.update("INSERT INTO role_permissions VALUES (?,'permissions.assign')",alternateRole);
        service.delete(user);
        assertTrue(service.find("manager@example.com").isEmpty());
        assertThrows(ResponseStatusException.class,()->service.delete(alternateUser));
    }
}
