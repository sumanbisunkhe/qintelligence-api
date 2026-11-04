package com.qpixel.edi.workspace;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionSynchronization;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class DocumentEventsTest {
    private static class RecordedEvents extends DocumentEvents {
        final List<Object> sent = new ArrayList<>();
        @Override protected void broadcast(String event, Object data) { sent.add(data); }
    }
    @Test void changesPublishOnlyAfterCommit() {
        var events = new RecordedEvents(); UUID id=UUID.randomUUID();
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            events.changed(id);
            assertTrue(events.sent.isEmpty());
            TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
            assertEquals(List.of(Map.of("documentId",id.toString())), events.sent);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
    }
    @Test void rolledBackChangesDoNotPublish() {
        var events = new RecordedEvents();
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            events.changed(UUID.randomUUID());
            TransactionSynchronizationManager.getSynchronizations().forEach(s -> s.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));
            assertTrue(events.sent.isEmpty());
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
    }
    @Test void committedRepositoryChangesPublishImmediatelyWithoutOuterTransaction() {
        var events = new RecordedEvents(); events.changed("document");
        assertEquals(List.of(Map.of("documentId","document")),events.sent);
    }
}
