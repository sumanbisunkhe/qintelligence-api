package com.qpixel.edi.auth;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.TestPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import tools.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest @AutoConfigureMockMvc
@TestPropertySource(properties={
 "spring.datasource.url=jdbc:h2:mem:jwt-auth;DB_CLOSE_DELAY=-1", "spring.datasource.driver-class-name=org.h2.Driver",
 "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect", "spring.sql.init.mode=never",
 "spring.jpa.hibernate.ddl-auto=create-drop", "spring.session.jdbc.initialize-schema=always", "app.jobs.enabled=false",
 "app.auth.jwt-secret=dGVzdC1vbmx5LWp3dC1zaWduaW5nLWtleS0zMi1ieXRlcy1taW5pbXVt"
})
class JwtAuthenticationTest {
    @org.springframework.test.context.bean.override.mockito.MockitoBean com.qpixel.edi.workspace.AuditService audit;
    @Autowired MockMvc mvc; @Autowired JdbcTemplate jdbc; @Autowired AccountService accounts;
    @Autowired ObjectMapper mapper; @Autowired JwtEncoder encoder; @Autowired JwtDecoder decoder;
    @BeforeEach void setup() {
        jdbc.execute("CREATE TABLE IF NOT EXISTS app_users(id uuid PRIMARY KEY,email varchar(254) UNIQUE,password_hash varchar(100),roles varchar(300),enabled boolean DEFAULT true,token_version integer DEFAULT 0,created_at timestamp DEFAULT CURRENT_TIMESTAMP)");
        jdbc.update("DELETE FROM app_users");
        accounts.create("admin@example.test","correct-password-123",List.of("ROLE_SUPERVISOR"));
        accounts.create("operator@example.test","correct-password-123",List.of("ROLE_OPERATOR"));
    }
    private String login(String email) throws Exception {
        var response=mvc.perform(post("/api/v1/auth/login").contentType("application/json")
                .content(mapper.writeValueAsString(java.util.Map.of("email",email,"password","correct-password-123"))))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"))
                .andReturn().getResponse();
        assertTrue(response.getHeader("Set-Cookie").contains("HttpOnly"));
        assertTrue(response.getHeader("Set-Cookie").contains("Max-Age=86400"));
        assertEquals(86400, mapper.readTree(response.getContentAsString()).path("expiresIn").asInt());
        return mapper.readTree(response.getContentAsString()).path("accessToken").asString();
    }
    @Test void adminRoleCanManageUsersAndSettingsAndPreservesLastAdministrator() throws Exception {
        var admin = accounts.create("new-admin@example.test","correct-password-123",List.of("ROLE_ADMIN"));
        String token = login(admin.email());
        mvc.perform(get("/api/v1/users").header("Authorization","Bearer "+token)).andExpect(status().isOk());
        mvc.perform(get("/api/v1/categories").header("Authorization","Bearer "+token)).andExpect(status().isOk());
        accounts.delete(accounts.find("admin@example.test").orElseThrow().id());
        assertThrows(org.springframework.web.server.ResponseStatusException.class, () -> accounts.delete(admin.id()));
        assertThrows(org.springframework.web.server.ResponseStatusException.class, () -> accounts.update(admin.id(),admin.email(),"",List.of("ROLE_OPERATOR"),true));
        assertThrows(org.springframework.web.server.ResponseStatusException.class, () -> accounts.update(admin.id(),admin.email(),"",admin.roles(),false));
        accounts.update(admin.id(),admin.email(),"",List.of("ROLE_SUPERVISOR"),true);
    }

    @Test void validLoginReturnsSignedJwtAndSessionIdentity() throws Exception {
        String token=login("ADMIN@EXAMPLE.TEST");
        assertEquals("admin@example.test",decoder.decode(token).getSubject());
        var jwt = decoder.decode(token);
        assertEquals(86400, java.time.Duration.between(jwt.getIssuedAt(), jwt.getExpiresAt()).getSeconds());
        mvc.perform(get("/api/v1/session").header("Authorization","Bearer "+token)).andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("admin@example.test"));
        assertNotEquals("correct-password-123",accounts.find("admin@example.test").orElseThrow().hash());
    }
    @Test void rejectsMissingInvalidExpiredAndTamperedTokens() throws Exception {
        mvc.perform(get("/api/v1/session")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/session").header("Authorization","Bearer invalid")).andExpect(status().isUnauthorized());
        var claims=JwtClaimsSet.builder().issuer("qscan").subject("admin@example.test").issuedAt(Instant.now().minusSeconds(600))
                .expiresAt(Instant.now().minusSeconds(120)).build();
        String expired=encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(),claims)).getTokenValue();
        mvc.perform(get("/api/v1/session").header("Authorization","Bearer "+expired)).andExpect(status().isUnauthorized());
        String token=login("admin@example.test");
        String[] parts=token.split("\\.");parts[1]=java.util.Base64.getUrlEncoder().withoutPadding().encodeToString("{\"sub\":\"attacker\"}".getBytes());
        mvc.perform(get("/api/v1/session").header("Authorization","Bearer "+String.join(".",parts))).andExpect(status().isUnauthorized());
    }
    @Test void badCredentialsDoNotRevealWhichFieldFailed() throws Exception {
        for (String email:List.of("admin@example.test","missing@example.test"))
            mvc.perform(post("/api/v1/auth/login").contentType("application/json").content(mapper.writeValueAsString(java.util.Map.of("email",email,"password","wrong-password"))))
                    .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.message").value("Invalid email or password"));
    }
    @Test void cookieSupportsReadOnlyMediaButCannotAuthorizeMutations() throws Exception {
        String token=login("admin@example.test");
        mvc.perform(get("/api/v1/session").cookie(new Cookie("qscan_access",token))).andExpect(status().isOk());
        mvc.perform(post("/api/v1/auth/logout").cookie(new Cookie("qscan_access",token))).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/auth/logout").header("Authorization","Bearer "+token)).andExpect(status().isNoContent());
    }
    @Test void onlySupervisorCanCreateAccounts() throws Exception {
        mvc.perform(post("/api/v1/auth/users").header("Authorization","Bearer "+login("operator@example.test"))
                .contentType("application/json").content("{\"email\":\"new@example.test\",\"password\":\"new-password-123\",\"roles\":[\"ROLE_OPERATOR\"]}"))
                .andExpect(status().isForbidden());
    }

    @Test void administratorCanCreateReadUpdateAndDeleteLoginAccounts() throws Exception {
        String admin=login("admin@example.test");
        String input="{\"email\":\"new@example.test\",\"password\":\"new-password-123\",\"roles\":[\"ROLE_OPERATOR\"]}";
        var created=mvc.perform(post("/api/v1/users").header("Authorization","Bearer "+admin).contentType("application/json").content(input))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.hash").doesNotExist()).andReturn().getResponse();
        String id=mapper.readTree(created.getContentAsString()).path("id").asString();
        mvc.perform(get("/api/v1/users/"+id).header("Authorization","Bearer "+admin)).andExpect(status().isOk()).andExpect(jsonPath("$.email").value("new@example.test"));
        mvc.perform(get("/api/v1/users").header("Authorization","Bearer "+admin)).andExpect(status().isOk());
        var signed=mvc.perform(post("/api/v1/auth/login").contentType("application/json")
                .content("{\"email\":\"new@example.test\",\"password\":\"new-password-123\"}"))
                .andExpect(status().isOk()).andReturn().getResponse();
        String oldToken=mapper.readTree(signed.getContentAsString()).path("accessToken").asString();
        mvc.perform(put("/api/v1/users/"+id).header("Authorization","Bearer "+admin).contentType("application/json")
                .content("{\"email\":\"updated@example.test\",\"password\":\"changed-password-123\",\"roles\":[\"ROLE_REVIEWER\"],\"enabled\":true}"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/session").header("Authorization","Bearer "+oldToken)).andExpect(status().isUnauthorized());
        var renewed=mvc.perform(post("/api/v1/auth/login").contentType("application/json")
                .content("{\"email\":\"updated@example.test\",\"password\":\"changed-password-123\"}"))
                .andExpect(status().isOk()).andReturn().getResponse();
        String newToken=mapper.readTree(renewed.getContentAsString()).path("accessToken").asString();
        mvc.perform(delete("/api/v1/users/"+id).header("Authorization","Bearer "+admin)).andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/session").header("Authorization","Bearer "+newToken)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/users/"+id).header("Authorization","Bearer "+admin)).andExpect(status().isNotFound());
    }
    @Test void operatorCannotManageUsersAndLastAdministratorCannotBeDeleted() throws Exception {
        String operator=login("operator@example.test");
        mvc.perform(get("/api/v1/users").header("Authorization","Bearer "+operator)).andExpect(status().isForbidden());
        var id=accounts.find("admin@example.test").orElseThrow().id();
        mvc.perform(delete("/api/v1/users/"+id).header("Authorization","Bearer "+operator)).andExpect(status().isForbidden());
        mvc.perform(delete("/api/v1/users/"+id).header("Authorization","Bearer "+login("admin@example.test"))).andExpect(status().isConflict());
    }
    @Test void disablingAccountRejectsLoginAndExistingToken() throws Exception {
        String token=login("operator@example.test");var user=accounts.find("operator@example.test").orElseThrow();
        accounts.update(user.id(),user.email(),"",user.roles(),false);
        mvc.perform(get("/api/v1/session").header("Authorization","Bearer "+token)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/auth/login").contentType("application/json")
                .content("{\"email\":\"operator@example.test\",\"password\":\"correct-password-123\"}"))
                .andExpect(status().isUnauthorized());
    }
    @Test void administratorManagesCategoriesAndOperatorsCannotAccessSettings() throws Exception {
        String admin=login("admin@example.test");
        String payload="{\"name\":\"Survey fee\",\"description\":\"Surveyor expenses\",\"isActive\":true}";
        var created=mvc.perform(post("/api/v1/categories").header("Authorization","Bearer "+admin).contentType("application/json").content(payload))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.isActive").value(true)).andReturn().getResponse();
        var category=mapper.readTree(created.getContentAsString());
        String id=category.path("id").asString();
        String createdAt=category.path("createdAt").asString();
        assertFalse(createdAt.isBlank());
        assertFalse(category.path("updatedAt").asString().isBlank());
        mvc.perform(get("/api/v1/categories/"+id).header("Authorization","Bearer "+admin)).andExpect(status().isOk()).andExpect(jsonPath("$.name").value("Survey fee"));
        mvc.perform(get("/api/v1/categories").header("Authorization","Bearer "+admin)).andExpect(status().isOk());
        String operator=login("operator@example.test");
        mvc.perform(get("/api/v1/categories").header("Authorization","Bearer "+operator)).andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/categories").header("Authorization","Bearer "+operator).contentType("application/json").content(payload)).andExpect(status().isForbidden());
        mvc.perform(delete("/api/v1/categories/"+id).header("Authorization","Bearer "+operator)).andExpect(status().isForbidden());
        mvc.perform(put("/api/v1/categories/"+id).header("Authorization","Bearer "+admin).contentType("application/json").content("{\"name\":\"Tax invoice\",\"description\":\"Updated description\",\"isActive\":false}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.name").value("Tax invoice")).andExpect(jsonPath("$.isActive").value(false)).andExpect(jsonPath("$.createdAt").value(createdAt));
        mvc.perform(post("/api/v1/categories").header("Authorization","Bearer "+admin).contentType("application/json").content(mapper.writeValueAsString(java.util.Map.of("name"," ","description","","isActive",true)))).andExpect(status().isBadRequest());
        mvc.perform(delete("/api/v1/categories/"+id).header("Authorization","Bearer "+admin)).andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/categories/"+id).header("Authorization","Bearer "+admin)).andExpect(status().isNotFound());
    }
}
