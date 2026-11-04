package com.qpixel.edi.auth;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.server.ResponseStatusException;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class UserSearchTest {
    @Test void searchesFiltersAndPaginatesAcrossAllUsers() {
        var jdbc=new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1"));
        jdbc.execute("CREATE TABLE app_users(id uuid,email varchar,roles varchar,password_hash varchar,enabled boolean,token_version int)");
        jdbc.update("INSERT INTO app_users VALUES (?,?,?,'hash',true,0)",UUID.randomUUID(),"admin@example.com","ROLE_ADMIN");
        jdbc.update("INSERT INTO app_users VALUES (?,?,?,'hash',true,0)",UUID.randomUUID(),"operator@example.com","ROLE_OPERATOR,ROLE_REVIEWER");
        jdbc.update("INSERT INTO app_users VALUES (?,?,?,'hash',false,0)",UUID.randomUUID(),"reviewer@example.com","ROLE_REVIEWER");
        var accounts=new AccountService(jdbc,mock(PasswordEncoder.class));
        var first=accounts.search("",0,2,null,null);
        assertEquals(3,first.totalElements());assertEquals(2,first.totalPages());assertEquals(2,first.content().size());
        assertEquals(1,accounts.search("",1,2,null,null).content().size());
        var filtered=accounts.search("EXAMPLE",0,10,"ROLE_REVIEWER",true);
        assertEquals(1,filtered.totalElements());assertEquals("operator@example.com",filtered.content().get(0).email());
        assertEquals(1,accounts.search("",0,10,null,false).totalElements());
        assertEquals(0,accounts.search("missing",0,10,null,null).totalElements());
        assertThrows(ResponseStatusException.class,()->accounts.search("",-1,10,null,null));
        assertThrows(ResponseStatusException.class,()->accounts.search("",0,101,null,null));
        assertThrows(ResponseStatusException.class,()->accounts.search("",0,10,"ADMIN",null));
    }
}
