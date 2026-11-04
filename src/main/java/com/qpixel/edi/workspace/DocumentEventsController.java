package com.qpixel.edi.workspace;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import jakarta.servlet.http.HttpServletResponse;
@RestController
public class DocumentEventsController {
    private final DocumentEvents events;
    public DocumentEventsController(DocumentEvents events) { this.events = events; }
    @GetMapping(value="/api/v1/documents/events", produces=MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-cache, no-transform");
        response.setHeader("X-Accel-Buffering", "no");
        return events.connect();
    }
}
