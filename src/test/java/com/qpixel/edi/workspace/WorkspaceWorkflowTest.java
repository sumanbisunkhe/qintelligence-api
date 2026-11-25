package com.qpixel.edi.workspace;

import com.qpixel.edi.dto.*;
import com.qpixel.edi.service.QuickExtractionService;
import com.qpixel.edi.repository.DocumentRepository;
import com.qpixel.edi.entity.DocumentStatus;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.test.context.support.WithMockUser;
import tools.jackson.databind.ObjectMapper;
import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.sql.*;
import javax.sql.DataSource;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;

@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties={
 "app.auth.jwt-secret=dGVzdC1vbmx5LWp3dC1zaWduaW5nLWtleS0zMi1ieXRlcy1taW5pbXVt",
    "spring.datasource.url=jdbc:postgresql://127.0.0.1:55432/edi_integration",
    "spring.datasource.username=sumanbisunkhe", "spring.datasource.driver-class-name=org.postgresql.Driver", "spring.jpa.database-platform=org.hibernate.dialect.PostgreSQLDialect", "spring.session.jdbc.initialize-schema=never", "spring.datasource.password=",
    "app.security.local-username=operator", "app.security.local-password=integration-password-only-123456",
    "app.storage.root=/tmp/edi-integration-storage", "app.jobs.enabled=false",
    "spring.jpa.hibernate.ddl-auto=validate", "spring.sql.init.mode=always", "spring.sql.init.schema-locations=classpath:db/local-schema.sql", "spring.sql.init.separator=@@"
})
@EnabledIfEnvironmentVariable(named="RUN_POSTGRES_TESTS",matches="true")
class WorkspaceWorkflowTest {
    @Autowired MockMvc mvc;
    @Autowired org.springframework.web.context.WebApplicationContext context;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper mapper;
    @Autowired DocumentRepository documents;
    @Autowired DataSource source;
    @Autowired AuditService audit;
    @Autowired com.qpixel.edi.service.DocumentProcessingService processor;
    @MockitoBean QuickExtractionService extractor;

    @BeforeEach void resetDatabase() throws Exception {
        mvc=org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup(context)
            .apply(org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity()).build();
        try(var connection=source.getConnection()){assertTrue(connection.getMetaData().getURL().endsWith("/edi_integration"));}
        jdbc.execute("TRUNCATE capture_pages,review_versions,exchange_records,processing_jobs,document_fields,documents,physical_movements,claim_cases,audit_events CASCADE");
        when(extractor.quickExtract(any(),any(),any(),any())).thenAnswer(invocation->{
            var result=new ClaimFormData();result.setDocumentType("MISCELLANEOUS");
            var raw=new FieldData();raw.setValue("Claim TEST-42 original machine text");raw.setConfidence(1);
            var field=new FieldData();field.setValue("wrong claimant");field.setConfidence(.3);field.setNeedsReview(true);
            result.getFields().put("rawText",raw);result.getFields().put("claimantName",field);return result;
        });
    }
    byte[] pdf(int pages) throws Exception {
        try(var doc=new PDDocument();var out=new ByteArrayOutputStream()) {
            for(int n=0;n<pages;n++) {
                var page=new PDPage();doc.addPage(page);
                try(var stream=new PDPageContentStream(doc,page)) {
                    stream.beginText();stream.setFont(PDType1Font.HELVETICA,12);stream.newLineAtOffset(30,700);stream.showText("Claim TEST-42 page "+(n+1));stream.endText();
                }
            }
            doc.save(out);return out.toByteArray();
        }
    }
    Map<String,Object> json(String value) {return mapper.readValue(value,Map.class);}
    UUID createCapture() throws Exception {
        var response=mvc.perform(post("/api/v1/captures").with(csrf()).contentType("application/json").content("{\"documentType\":\"MISCELLANEOUS\"}"))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return UUID.fromString(json(response).get("id").toString());
    }
    void addPdf(UUID id,int pages) throws Exception {
        mvc.perform(multipart("/api/v1/captures/"+id+"/pages").file(new MockMultipartFile("file","test.pdf","application/pdf",pdf(pages))).with(csrf())).andExpect(status().isOk()).andExpect(jsonPath("$.document.documentName").value("test.pdf"));
    }
    @Test void anonymousReadsRequireAuthentication() throws Exception {
        mvc.perform(get("/api/v1/documents")).andExpect(status().isUnauthorized());
    }
    @Test @WithMockUser(roles="APPROVER") void approverCannotUploadOrCreateClaim() throws Exception {
        mvc.perform(post("/api/v1/captures").with(csrf()).contentType("application/json").content("{}" )).andExpect(status().isForbidden());
    }
    @Test @WithMockUser(roles="OPERATOR") void mutationsRequireCsrf() throws Exception {
        mvc.perform(post("/api/v1/captures").contentType("application/json").content("{}")).andExpect(status().isForbidden());
    }
    @Test @WithMockUser(roles={"OPERATOR","REVIEWER"}) void pagesRemainOneDocumentAndFinalizationQueuesDurably() throws Exception {
        UUID id=createCapture();addPdf(id,2);addPdf(id,1);
        assertEquals(1,documents.count());assertEquals(3,documents.findById(id).orElseThrow().getPageCount());
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM processing_jobs",Integer.class));
        mvc.perform(post("/api/v1/captures/"+id+"/finalize").with(csrf()).header("If-Match",2)).andExpect(status().isOk());
        var doc=documents.findById(id).orElseThrow();assertEquals(DocumentStatus.QUEUED,doc.getStatus());
        try(var composed=PDDocument.load(Path.of(doc.getOriginalPath()).toFile())){assertEquals(3,composed.getNumberOfPages());}
        assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM processing_jobs WHERE state='QUEUED'",Integer.class));
        mvc.perform(post("/api/v1/captures/"+id+"/pages").with(csrf())).andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/captures/"+id+"/finalize").with(csrf()).header("If-Match",2)).andExpect(status().isConflict());
        assertEquals(doc.getOriginalSha256(),FileInspection.sha256(Path.of(doc.getOriginalPath())));
    }
    @Test @WithMockUser(roles={"OPERATOR","REVIEWER"}) void reviewPreservesMachineEvidenceAndRejectsStaleEditors() throws Exception {
        UUID id=createCapture();addPdf(id,1);
        mvc.perform(post("/api/v1/captures/"+id+"/finalize").with(csrf()).header("If-Match",1)).andExpect(status().isOk());
        processor.processAsync(id);
        var machine=documents.findById(id).orElseThrow();assertEquals(DocumentStatus.REVIEW_REQUIRED,machine.getStatus());
        String sourceText=Files.readString(Path.of(machine.getMachineJsonPath()));
        String request="{\"expectedVersion\":0,\"decision\":\"VERIFIED\",\"data\":{\"fields\":{\"claimantName\":{\"value\":\"Correct name\"},\"rawText\":{\"value\":\"tampered\"}}}}";
        mvc.perform(put("/api/v1/documents/"+id+"/review").with(csrf()).contentType("application/json").content(request)).andExpect(status().isOk());
        var doc=documents.findById(id).orElseThrow();assertEquals("VERIFIED",doc.getReviewState());assertEquals(1,doc.getReviewVersion());
        assertEquals(sourceText,Files.readString(Path.of(doc.getMachineJsonPath())));
        mvc.perform(get("/api/v1/documents/"+id+"/history")).andExpect(status().isOk()).andExpect(jsonPath("$.reviews[0].version").value(1));
        var reviewed=mapper.readValue(Files.readString(Path.of(doc.getJsonPath())),ClaimFormData.class);
        assertEquals("Claim TEST-42 original machine text",reviewed.getFields().get("rawText").getValue());
        mvc.perform(put("/api/v1/documents/"+id+"/review").with(csrf()).contentType("application/json").content(request)).andExpect(status().isConflict());
        mvc.perform(post("/api/v1/documents/"+id+"/exchange").with(csrf()).param("partner","test partner").param("format","xml")).andExpect(status().isOk());
        assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM exchange_records",Integer.class));
    }
    @Test @WithMockUser(roles="OPERATOR") void rejectsSpoofedFilesAndStalePageEdits() throws Exception {
        UUID id=createCapture();
        mvc.perform(multipart("/api/v1/captures/"+id+"/pages").file(new MockMultipartFile("file","fake.pdf","application/pdf","<script>x</script>".getBytes())).with(csrf())).andExpect(status().isBadRequest());
        addPdf(id,1);
        UUID page=jdbc.queryForObject("SELECT id FROM capture_pages WHERE document_id=?",UUID.class,id);
        String request="{\"expectedVersion\":0,\"pages\":[{\"id\":\""+page+"\",\"rotation\":90,\"excluded\":false}]}";
        mvc.perform(put("/api/v1/captures/"+id+"/pages").with(csrf()).contentType("application/json").content(request)).andExpect(status().isConflict());
    }
    @Test @WithMockUser(roles={"OPERATOR","SUPERVISOR"}) void archivePreservesOriginalAndRemovesSearchResult() throws Exception {
        UUID id=createCapture();addPdf(id,1);
        mvc.perform(post("/api/v1/captures/"+id+"/finalize").with(csrf()).header("If-Match",1)).andExpect(status().isOk());
        var path=documents.findById(id).orElseThrow().getOriginalPath();
        mvc.perform(delete("/api/v1/documents/"+id).with(csrf())).andExpect(status().isOk());
        assertTrue(Files.exists(Path.of(path)));assertTrue(documents.findById(id).orElseThrow().isArchived());
        mvc.perform(get("/api/v1/documents")).andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(0));
    }
    @Test @WithMockUser(roles="OPERATOR") void liveWorkerLockPreventsDuplicateProcessingAndDeadWorkerIsRecovered() throws Exception {
        UUID id=createCapture();addPdf(id,1);
        mvc.perform(post("/api/v1/captures/"+id+"/finalize").with(csrf()).header("If-Match",1)).andExpect(status().isOk());
        jdbc.update("UPDATE processing_jobs SET state='RUNNING',attempts=1,next_attempt_at=now()-interval '1 minute' WHERE document_id=?",id);
        var worker=new ProcessingJobs(jdbc,source,processor,documents,audit,true,new DocumentEvents());
        long key=id.getMostSignificantBits()^id.getLeastSignificantBits();
        try(var connection=source.getConnection();var statement=connection.prepareStatement("SELECT pg_advisory_lock(?)")) {
            statement.setLong(1,key);statement.execute();worker.poll();verifyNoInteractions(extractor);
            try(var unlock=connection.prepareStatement("SELECT pg_advisory_unlock(?)")){unlock.setLong(1,key);unlock.execute();}
        }
        worker.poll();verify(extractor).quickExtract(any(),eq(id),any(),any());
        assertEquals("SUCCEEDED",jdbc.queryForObject("SELECT state FROM processing_jobs WHERE document_id=?",String.class,id));
    }
    @Test @WithMockUser(roles={"OPERATOR","REVIEWER","SUPERVISOR"})
    void frozenSharesExpireAndCanBeRevoked() throws Exception {
        UUID id=createCapture();addPdf(id,1);
        mvc.perform(post("/api/v1/captures/"+id+"/finalize").with(csrf()).header("If-Match",1)).andExpect(status().isOk());
        processor.processAsync(id);
        String review="{\"expectedVersion\":0,\"decision\":\"VERIFIED\",\"data\":{\"fields\":{\"claimantName\":{\"value\":\"Verified claimant\"}}}}";
        mvc.perform(put("/api/v1/documents/"+id+"/review").with(csrf()).contentType("application/json").content(review)).andExpect(status().isOk());
        String body=mvc.perform(post("/api/v1/documents/"+id+"/shares").with(csrf()).contentType("application/json")
            .content("{\"expiresInMinutes\":60,\"expectedVersion\":1}")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        var grant=json(body);String url=grant.get("url").toString();String token=url.substring(url.lastIndexOf('/')+1);
        mvc.perform(get("/api/v1/shared/"+token).with(anonymous())).andExpect(status().isOk());
        String stored=jdbc.queryForObject("SELECT token_sha256 FROM share_grants WHERE document_id=?",String.class,id);
        assertNotEquals(token,stored);
        mvc.perform(delete("/api/v1/documents/"+id+"/shares/"+grant.get("id")).with(csrf())).andExpect(status().isOk());
        mvc.perform(get("/api/v1/shared/"+token).with(anonymous())).andExpect(status().isNotFound());
    }
    @Test @WithMockUser(roles="OPERATOR")
    void uploadRetryWithSameKeyDoesNotDuplicatePages() throws Exception {
        UUID id=createCapture();byte[] source=pdf(2);
        for(int n=0;n<2;n++) mvc.perform(multipart("/api/v1/captures/"+id+"/pages").file(new MockMultipartFile("file","test.pdf","application/pdf",source)).header("Idempotency-Key","capture-source-1").with(csrf())).andExpect(status().isOk());
        assertEquals(2,jdbc.queryForObject("SELECT count(*) FROM capture_pages WHERE document_id=?",Integer.class,id));
    }
    @Test @WithMockUser(roles="OPERATOR")
    void fiftyPagesRemainOneDocument() throws Exception {
        UUID id=createCapture();addPdf(id,50);
        mvc.perform(post("/api/v1/captures/"+id+"/finalize").with(csrf()).header("If-Match",1)).andExpect(status().isOk());
        assertEquals(1,documents.count());assertEquals(50,documents.findById(id).orElseThrow().getPageCount());
    }

    @Test void configuredLocalPasswordCanAuthenticate() throws Exception {
        mvc.perform(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestBuilders.formLogin("/login")
            .user("operator").password("integration-password-only-123456"))
            .andExpect(status().isNoContent())
            .andExpect(org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.authenticated());
    }

}
