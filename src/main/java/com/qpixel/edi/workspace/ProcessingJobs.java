package com.qpixel.edi.workspace;

import com.qpixel.edi.service.DocumentProcessingService;
import com.qpixel.edi.entity.DocumentStatus;
import com.qpixel.edi.repository.DocumentRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.scheduling.annotation.*;
import org.springframework.beans.factory.annotation.Value;
import javax.sql.DataSource;
import java.sql.*;
import java.util.*;
import org.slf4j.LoggerFactory;

/** Durable PostgreSQL queue. A dedicated session advisory lock fences live workers,
 * including long OCR runs. RUNNING jobs are recoverable after process/connection death.
 * Deploy behind a direct/session-pooled PostgreSQL connection, never transaction pooling. */
@Service @EnableScheduling
public class ProcessingJobs {
    private final JdbcTemplate jdbc;
    private final DataSource source;
    private final DocumentProcessingService processor;
    private final DocumentRepository documents;
    private final AuditService audit;
    private final boolean enabled;
    private final DocumentEvents events;
    public ProcessingJobs(JdbcTemplate jdbc, DataSource source, DocumentProcessingService processor,
            DocumentRepository documents, AuditService audit, @Value("${app.jobs.enabled:true}") boolean enabled, DocumentEvents events) {
        this.jdbc=jdbc;this.source=source;this.processor=processor;this.documents=documents;this.audit=audit;this.enabled=enabled;this.events=events;
    }
    public void enqueue(UUID id) {
        jdbc.update("INSERT INTO processing_jobs(document_id) VALUES (?) ON CONFLICT(document_id) DO UPDATE SET state='QUEUED',attempts=0,next_attempt_at=now(),last_error=NULL,updated_at=now()",id);
        events.changed(id);
    }
    @Scheduled(fixedDelayString="${app.jobs.poll-ms:2000}")
    public void poll() {
        if(!enabled) return;
        var ids=jdbc.query("SELECT document_id FROM processing_jobs WHERE state IN ('QUEUED','RUNNING') AND next_attempt_at<=now() ORDER BY next_attempt_at LIMIT 16",
            (rs,n)->rs.getObject(1,UUID.class));
        for(UUID id:ids) {
            // Stable lock key per document. Rare hash collisions only serialize unrelated work.
            long key=id.getMostSignificantBits() ^ id.getLeastSignificantBits();
            try(Connection lock=source.getConnection()) {
                if(!tryLock(lock,key)) continue;
                try {
                    var claimed=jdbc.query("UPDATE processing_jobs SET state='RUNNING',attempts=attempts+1,next_attempt_at=now()+interval '1 minute',updated_at=now() WHERE document_id=? AND state IN ('QUEUED','RUNNING') AND next_attempt_at<=now() RETURNING attempts",
                        (rs,n)->rs.getInt(1),id);
                    if(claimed.isEmpty()) continue;
                    int attempts=claimed.get(0);
                    if(documents.findById(id).map(d->d.isArchived() || "VERIFIED".equals(d.getReviewState())).orElse(true)) {
                        jdbc.update("UPDATE processing_jobs SET state='CANCELLED',updated_at=now() WHERE document_id=?",id); continue;
                    }
                    if(attempts>3) { fail(id,attempts); continue; }
                    boolean alreadyPublished=documents.findById(id).map(d->d.getMachineJsonPath()!=null &&
                        (d.getStatus()==DocumentStatus.REVIEW_REQUIRED || d.getStatus()==DocumentStatus.COMPLETED)).orElse(false);
                    if(!alreadyPublished) processor.processAsync(id); // Resume from a committed publication after a crash.
                    boolean success=documents.findById(id).map(d->d.getStatus()!=DocumentStatus.FAILED).orElse(false);
                    if(success) {
                        jdbc.update("UPDATE processing_jobs SET state='SUCCEEDED',last_error=NULL,updated_at=now() WHERE document_id=?",id);
                        audit.record("PROCESSING_SUCCEEDED",id,Map.of("attempt",attempts,"engine","tesseract/embedded-text"));
                    } else fail(id,attempts);
                } finally { unlock(lock,key); }
            } catch(Exception ex) {
                LoggerFactory.getLogger(getClass()).error("Processing queue failure for {}",id,ex);
            }
            break; // Bound each scheduler iteration; multiple replicas cooperate through locks.
        }
    }
    private void fail(UUID id,int attempts) {
        jdbc.update("UPDATE processing_jobs SET state=?,last_error='Processing failed; inspect restricted worker logs',next_attempt_at=now()+(? * interval '1 second'),updated_at=now() WHERE document_id=?",
            attempts>=3 ? "FAILED" : "QUEUED",Math.min(3600,30*(1<<Math.min(attempts,6))),id);
        audit.record("PROCESSING_FAILED",id,Map.of("attempt",attempts));
    }
    private boolean tryLock(Connection c,long key) throws SQLException {
        try(var s=c.prepareStatement("SELECT pg_try_advisory_lock(?)")) { s.setLong(1,key);try(var r=s.executeQuery()){r.next();return r.getBoolean(1);} }
    }
    private void unlock(Connection c,long key) throws SQLException {
        try(var s=c.prepareStatement("SELECT pg_advisory_unlock(?)")) { s.setLong(1,key);s.execute(); }
    }
}
