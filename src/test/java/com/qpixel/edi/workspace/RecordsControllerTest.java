package com.qpixel.edi.workspace;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.web.server.ResponseStatusException;
import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.*;

class RecordsControllerTest {
    @Test void handoverPreservesPreviousCustodyAndLogsActor() {
        var jdbc=mock(JdbcTemplate.class);var audit=mock(AuditService.class);UUID id=UUID.randomUUID();
        when(jdbc.queryForList("SELECT id,archived,captured_by FROM documents WHERE id=? FOR UPDATE",id)).thenReturn(List.of(Map.of("id",id,"archived",false)));
        when(jdbc.queryForMap("SELECT * FROM document_custody WHERE document_id=?",id)).thenReturn(Map.of("version",2L,"holder","Alice","location","Cabinet A","reference","REF-1"));
        when(jdbc.queryForList("SELECT email FROM app_users WHERE lower(email)=? AND enabled=true FOR SHARE","bob")).thenReturn(List.of(Map.of("email","Bob")));
        when(audit.actor()).thenReturn("operator@example.test");
        new RecordsController(jdbc,audit).transfer(id,new RecordsController.Transfer(" Bob "," Cabinet B ","REF-2"," Sent for assessment ",2));
        verify(jdbc).update("UPDATE document_custody SET holder=?,location=?,reference=?,version=?,updated_at=CURRENT_TIMESTAMP WHERE document_id=?","Bob","Cabinet B","REF-2",3L,id);
        verify(jdbc).update(eq("INSERT INTO document_custody_transfers(id,document_id,version,from_holder,to_holder,from_location,to_location,from_reference,to_reference,note,actor) VALUES (?,?,?,?,?,?,?,?,?,?,?)"),any(UUID.class),eq(id),eq(3L),eq("Alice"),eq("Bob"),eq("Cabinet A"),eq("Cabinet B"),eq("REF-1"),eq("REF-2"),eq("Sent for assessment"),eq("operator@example.test"));
        verify(audit).record(eq("DOCUMENT_CUSTODY_TRANSFERRED"),eq(id),anyMap());
    }
    @Test void rejectsOutdatedHandoverWithoutWritingTransfer() {
        var jdbc=mock(JdbcTemplate.class);var audit=mock(AuditService.class);UUID id=UUID.randomUUID();
        when(jdbc.queryForList("SELECT id,archived,captured_by FROM documents WHERE id=? FOR UPDATE",id)).thenReturn(List.of(Map.of("id",id,"archived",false)));
        when(jdbc.queryForMap("SELECT * FROM document_custody WHERE document_id=?",id)).thenReturn(Map.of("version",3L));
        var error=assertThrows(ResponseStatusException.class,()->new RecordsController(jdbc,audit).transfer(id,new RecordsController.Transfer("Bob","Desk","","Transfer",2)));
        assertEquals(409,error.getStatusCode().value());verifyNoInteractions(audit);
        verify(jdbc,never()).update(startsWith("INSERT INTO document_custody_transfers"),any(Object[].class));
    }
    @Test void archivedDocumentCannotBeTransferred() {
        var jdbc=mock(JdbcTemplate.class);UUID id=UUID.randomUUID();
        when(jdbc.queryForList("SELECT id,archived,captured_by FROM documents WHERE id=? FOR UPDATE",id)).thenReturn(List.of(Map.of("id",id,"archived",true)));
        assertEquals(409,assertThrows(ResponseStatusException.class,()->new RecordsController(jdbc,mock(AuditService.class)).transfer(id,new RecordsController.Transfer("Bob","Desk","","Transfer",0))).getStatusCode().value());
        verify(jdbc,never()).update(anyString(),any(Object[].class));
    }
    @Test void listsSearchesAndFiltersDocumentRecordsWithPagination() {
        var jdbc=new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE"));
        jdbc.execute("CREATE TABLE documents(id uuid,document_name varchar,document_type varchar,document_type_raw varchar,status varchar,archived boolean,updated_at timestamp,captured_by varchar,review_state varchar,approval_submitted_by varchar)");
        jdbc.execute("CREATE TABLE document_custody(document_id uuid,holder varchar,location varchar,reference varchar,version bigint,updated_at timestamp)");
        var assigned=UUID.randomUUID();
        for(var id:List.of(assigned,UUID.randomUUID())) jdbc.update("INSERT INTO documents(id,document_name,document_type,document_type_raw,status,archived,updated_at,captured_by) VALUES (?, 'Claim file','MISCELLANEOUS','Supporting','COMPLETED',false,CURRENT_TIMESTAMP,NULL)",id);
        jdbc.update("INSERT INTO documents(id,document_name,document_type,document_type_raw,status,archived,updated_at,captured_by) VALUES (?, 'Archived','MISCELLANEOUS','Supporting','COMPLETED',true,CURRENT_TIMESTAMP,NULL)",UUID.randomUUID());
        jdbc.update("INSERT INTO document_custody VALUES (?,'Alice','Cabinet A','REF-1',1,CURRENT_TIMESTAMP)",assigned);
        var scanned=UUID.randomUUID();
        jdbc.update("INSERT INTO documents(id,document_name,document_type,document_type_raw,status,archived,updated_at,captured_by) VALUES (?, 'Scanned claim','MISCELLANEOUS','Supporting','COMPLETED',false,CURRENT_TIMESTAMP,'scanner-user@example.test')",scanned);
        var controller=new RecordsController(jdbc,mock(AuditService.class));
        assertEquals(3L,controller.list("","all",0,1).get("totalPages"));
        assertEquals(1,((List<?>)controller.list("","all",1,1).get("content")).size());
        assertEquals(1L,controller.list("","unassigned",0,20).get("totalElements"));
        assertEquals(2L,controller.list("","assigned",0,20).get("totalElements"));
        assertEquals(1L,controller.list("alice","all",0,20).get("totalElements"));
        assertEquals(1L,controller.list("REF-1","all",0,20).get("totalElements"));
        var scannedRows=(List<?>)controller.list("scanner-user","assigned",0,20).get("content");
        assertEquals("scanner-user@example.test",((Map<?,?>)scannedRows.get(0)).get("holder"));
        assertEquals(0L,controller.list("unknown","all",0,20).get("totalElements"));
        assertThrows(ResponseStatusException.class,()->controller.list("","bad",0,20));
    }
    @Test void rejectsDisabledOrUnknownNewHolder() {
        var jdbc=mock(JdbcTemplate.class);var audit=mock(AuditService.class);UUID id=UUID.randomUUID();
        when(jdbc.queryForList("SELECT id,archived,captured_by FROM documents WHERE id=? FOR UPDATE",id)).thenReturn(List.of(Map.of("id",id,"archived",false)));
        when(jdbc.queryForMap("SELECT * FROM document_custody WHERE document_id=?",id)).thenReturn(Map.of("version",0L));
        var error=assertThrows(ResponseStatusException.class,()->new RecordsController(jdbc,audit).transfer(id,new RecordsController.Transfer("disabled@example.test","Office","","Handover",0)));
        assertEquals(400,error.getStatusCode().value());verifyNoInteractions(audit);
        verify(jdbc,never()).update(startsWith("UPDATE document_custody SET"),any(Object[].class));
    }
    @Test void holderDropdownExcludesDisabledUsersAndOnlyReturnsPublicIdentity() {
        var jdbc=new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE"));
        jdbc.execute("CREATE TABLE app_users(id uuid,email varchar,enabled boolean,password_hash varchar)");
        jdbc.update("INSERT INTO app_users VALUES (?,'enabled@example.test',true,'private')",UUID.randomUUID());
        jdbc.update("INSERT INTO app_users VALUES (?,'disabled@example.test',false,'private')",UUID.randomUUID());
        var users=new RecordsController(jdbc,mock(AuditService.class)).holders();
        assertEquals(1,users.size());assertEquals("enabled@example.test",users.get(0).get("email"));
        assertEquals(Set.of("id","email"),users.get(0).keySet());
    }
}
