package com.qpixel.edi.workspace;

import org.springframework.stereotype.Service;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import java.util.Map;

@Service
public class DocumentEvents {
    private final java.util.concurrent.ConcurrentHashMap<SseEmitter,org.springframework.security.core.Authentication> clients = new java.util.concurrent.ConcurrentHashMap<>();
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;
    public DocumentEvents() { this.jdbc=null; }
    @org.springframework.beans.factory.annotation.Autowired
    public DocumentEvents(org.springframework.jdbc.core.JdbcTemplate jdbc) { this.jdbc=jdbc; }
    public SseEmitter connect() {
        var emitter = new SseEmitter(0L);
        var auth=org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        if(auth==null) throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.UNAUTHORIZED);
        clients.put(emitter,auth);
        emitter.onCompletion(() -> clients.remove(emitter));
        emitter.onTimeout(() -> clients.remove(emitter));
        emitter.onError(error -> clients.remove(emitter));
        send(emitter, "connected", Map.of("refresh", true));
        return emitter;
    }
    public void changed(Object documentId) {
        Runnable publish = () -> broadcast("document-changed", Map.of("documentId", documentId.toString()));
        if (TransactionSynchronizationManager.isSynchronizationActive()
                && TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { publish.run(); }
            });
        } else publish.run();
    }
    protected void broadcast(String event, Object data) {
        clients.forEach((client,auth) -> {
            if("document-changed".equals(event) && data instanceof Map<?,?> payload && jdbc!=null
                    && !com.qpixel.edi.auth.DocumentAccess.allowed(jdbc,auth,String.valueOf(payload.get("documentId")))) {
                // Invalidate cached lists after a transfer away without revealing another document's ID.
                send(client,event,Map.of("refresh",true,"invalidate",true)); return;
            }
            send(client,event,data);
        });
    }
    private void send(SseEmitter emitter, String event, Object data) {
        try { emitter.send(SseEmitter.event().name(event).data(data)); }
        catch (Exception error) { clients.remove(emitter); try { emitter.complete(); } catch (Exception ignored) { } }
    }
    @Scheduled(fixedDelay=15000)
    public void heartbeat() { broadcast("heartbeat", Map.of("alive", true)); }
}
