package com.qpixel.edi.workspace;
import com.qpixel.edi.controller.DocumentController;
import com.qpixel.edi.dto.ApiResponse;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
class ScannerUploadControllerTest {
    @Test void repeatedCaptureReturnsExistingDocumentWithoutRequeueing() throws Exception {
        var jdbc = mock(JdbcTemplate.class); var documents = mock(DocumentController.class);
        UUID capture = UUID.randomUUID(), document = UUID.randomUUID();
        var file = new MockMultipartFile("file", "scan.pdf", "application/pdf", "source".getBytes());
        when(jdbc.queryForList("SELECT document_id,sha256 FROM scanner_uploads WHERE capture_id=?", capture))
            .thenReturn(List.of(Map.of("document_id", document, "sha256", FileInspection.sha256("source"))));
        var result = new ScannerUploadController(jdbc, documents).upload(file, "MISCELLANEOUS", capture);
        assertEquals(document.toString(), ((Map<?,?>) result.getBody().getData()).get("documentId"));
        verifyNoInteractions(documents);
    }
    @Test void reusedKeyWithDifferentContentIsRejected() {
        var jdbc = mock(JdbcTemplate.class); var documents = mock(DocumentController.class);
        UUID key = UUID.randomUUID();
        when(jdbc.queryForList("SELECT document_id,sha256 FROM scanner_uploads WHERE capture_id=?", key))
            .thenReturn(List.of(Map.of("document_id", UUID.randomUUID(), "sha256", "different")));
        var controller = new ScannerUploadController(jdbc, documents);
        var error = assertThrows(ResponseStatusException.class, () -> controller.upload(
            new MockMultipartFile("file", "new bytes".getBytes()), "MISCELLANEOUS", key));
        assertEquals(409, error.getStatusCode().value()); verifyNoInteractions(documents);
    }
    @Test void newCaptureUsesExistingValidationAndProcessingQueue() throws Exception {
        var jdbc = mock(JdbcTemplate.class); var documents = mock(DocumentController.class);
        UUID key = UUID.randomUUID(), id = UUID.randomUUID();
        var file = new MockMultipartFile("file", "source".getBytes());
        ResponseEntity<ApiResponse<Object>> response = ResponseEntity.accepted().body(ApiResponse.success(Map.of("documentId", id.toString())));
        when(documents.upload(file, "MISCELLANEOUS", null, null)).thenReturn(response);
        assertSame(response, new ScannerUploadController(jdbc, documents).upload(file, "MISCELLANEOUS", key));
        verify(jdbc).update("INSERT INTO scanner_uploads(capture_id,document_id,sha256) VALUES (?,?,?)", key, id, FileInspection.sha256("source"));
    }
}
