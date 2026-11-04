package com.qpixel.edi.workspace;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AuditHistoryPaginationTest {
    @Test void paginatesCombinedActivityWithoutReadsOrDuplicateReviews() {
        var jdbc=new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE"));
        jdbc.execute("CREATE TABLE review_versions(document_id uuid,version bigint,decision varchar,actor varchar,reason varchar,sha256 varchar,created_at timestamp)");
        jdbc.execute("CREATE TABLE audit_events(id bigint,resource_id varchar,action varchar,actor varchar,details varchar,created_at timestamp)");
        var id=UUID.randomUUID();
        for(int i=1;i<=12;i++) {
            jdbc.update("INSERT INTO review_versions VALUES (?,?,?,?,?,?,DATEADD('SECOND',?,TIMESTAMP '2026-10-27 10:00:00'))",id,i,"DRAFT","reviewer","Page "+i+" reviewed","hash",i);
            jdbc.update("INSERT INTO audit_events VALUES (?,?,?,?,?,DATEADD('SECOND',?,TIMESTAMP '2026-10-27 10:00:00'))",i,id.toString(),"REVIEW_DRAFT","reviewer","{}",i);
        }
        for(int i=20;i<40;i++) jdbc.update("INSERT INTO audit_events VALUES (?,?,?,?,?,CURRENT_TIMESTAMP)",i,id.toString(),"DOCUMENT_READ","reader","{}");
        jdbc.update("INSERT INTO audit_events VALUES (?,?,?,?,?,TIMESTAMP '2026-10-27 11:00:00')",100,id.toString(),"PAGE_CATEGORY_UPDATED","operator","{}");
        var controller=new ReviewController(mock(ReviewService.class),jdbc,new ObjectMapper(),mock(com.qpixel.edi.auth.PermissionService.class));
        var first=controller.history(id,0,10);
        assertEquals(13L,first.get("totalElements")); assertEquals(2L,first.get("totalPages"));
        var events=(List<?>)first.get("events"); var reviews=(List<?>)first.get("reviews");
        assertEquals(1,events.size()); assertEquals(9,reviews.size());
        assertEquals(12L,((Map<?,?>)reviews.get(0)).get("version"));
        var second=controller.history(id,1,10);
        assertEquals(3,((List<?>)second.get("reviews")).size());
        assertTrue(((List<?>)second.get("events")).isEmpty());
        assertEquals(1,controller.history(id,99,10).get("page"));
        assertEquals(0L,controller.history(UUID.randomUUID(),0,10).get("totalElements"));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,()->controller.history(id,-1,10));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,()->controller.history(id,0,101));
    }
}
