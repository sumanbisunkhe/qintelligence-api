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
    @Test void savedPairingTokenIsEncryptedAndOnlyUsedToSignCredentials() throws Exception {
        var jdbc = mock(JdbcTemplate.class);
        var settings = mock(ScanSettingsController.class);
        var key = new javax.crypto.spec.SecretKeySpec(new byte[32], "HmacSHA256");
        var controller = new ScannerPairingController(jdbc, mock(AuditService.class), settings, key);
        var ciphertext = org.mockito.ArgumentCaptor.forClass(String.class);
        String token = "workstation-local-scanner-token-0123456789";
        assertTrue(controller.save(new ScannerPairingController.TokenInput(token)).configured());
        verify(jdbc).update(eq("UPDATE scan_settings SET pairing_token=? WHERE id=1"), ciphertext.capture());
        assertFalse(ciphertext.getValue().contains(token));
        when(jdbc.queryForObject("SELECT pairing_token FROM scan_settings WHERE id=1", String.class)).thenReturn(ciphertext.getValue());
        when(settings.get()).thenReturn(new ScanSettingsController.Settings(ScanSettingsController.Mode.BOTH));
        var revealed = controller.reveal();
        assertEquals("no-store", revealed.getHeaders().getCacheControl());
        assertEquals(token, revealed.getBody().token());
        var response = controller.credential(null, false);
        assertEquals("no-store", response.getHeaders().getCacheControl());
        String credential = response.getBody().token();
        int separator = credential.lastIndexOf('.');
        var mac = javax.crypto.Mac.getInstance("HmacSHA256");
        mac.init(new javax.crypto.spec.SecretKeySpec(token.getBytes(java.nio.charset.StandardCharsets.UTF_8), "HmacSHA256"));
        byte[] signature = mac.doFinal(credential.substring(0, separator).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertArrayEquals(signature, Base64.getUrlDecoder().decode(credential.substring(separator + 1)));
    }

    @Test void bothModesAllowEachScannerWorkflow() {
        var jdbc = mock(JdbcTemplate.class);
        var settings = new ScanSettingsController(jdbc, null);
        when(jdbc.queryForObject("SELECT mode FROM scan_settings WHERE id=1 FOR SHARE", String.class))
            .thenReturn("BOTH", "BOTH", "PROMPTED", "AUTOMATIC");
        assertDoesNotThrow(() -> settings.requireMode(ScanSettingsController.Mode.AUTOMATIC));
        assertDoesNotThrow(() -> settings.requireMode(ScanSettingsController.Mode.PROMPTED));
        assertThrows(ResponseStatusException.class, () -> settings.requireMode(ScanSettingsController.Mode.AUTOMATIC));
        assertThrows(ResponseStatusException.class, () -> settings.requireMode(ScanSettingsController.Mode.PROMPTED));
    }

    @Test void automaticUploadChecksModeBeforeProcessing() throws Exception {
        var jdbc = mock(JdbcTemplate.class);
        var documents = mock(DocumentController.class);
        var settings = mock(ScanSettingsController.class);
        doThrow(new ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT))
            .when(settings).requireMode(ScanSettingsController.Mode.AUTOMATIC);
        var controller = new ScannerUploadController(jdbc, documents, settings);
        var error = assertThrows(ResponseStatusException.class, () -> controller.upload(
            new MockMultipartFile("file", "source".getBytes()), "MISCELLANEOUS", UUID.randomUUID()));
        assertEquals(409, error.getStatusCode().value());
        verifyNoInteractions(jdbc, documents);
    }
    @Test void promptedCaptureLinksToCurrentCaseOnlyOnce() throws Exception {
        var jdbc = mock(JdbcTemplate.class);
        var audit = mock(AuditService.class);
        var settings = mock(ScanSettingsController.class);
        var scanner = mock(ScannerUploadController.class);
        UUID folder = UUID.randomUUID(), key = UUID.randomUUID(), id = UUID.randomUUID();
        var file = new MockMultipartFile("file", "source".getBytes());
        when(jdbc.queryForList("SELECT id FROM document_folders WHERE id=?", folder)).thenReturn(List.of(Map.of("id", folder)));
        when(jdbc.queryForObject("SELECT count(*) FROM document_types WHERE name=? AND is_active=true", Long.class, "Invoice")).thenReturn(1L);
        when(audit.actor()).thenReturn("operator@example.test");
        ResponseEntity<ApiResponse<Object>> accepted = ResponseEntity.accepted().body(ApiResponse.success(Map.of("documentId", id.toString())));
        ResponseEntity<ApiResponse<Object>> replay = ResponseEntity.ok(ApiResponse.success(Map.of("documentId", id.toString())));
        when(scanner.store(file, "Invoice", key, folder)).thenReturn(accepted, replay);
        var controller = new FileFolderController(jdbc, null, audit, null, settings, scanner);
        var context = org.springframework.security.core.context.SecurityContextHolder.getContext();
        context.setAuthentication(new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
            "operator@example.test", "", List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_OPERATOR"))));
        try {
            assertEquals(id, controller.addScan(folder, file, "Invoice", key).get("documentId"));
            assertEquals(id, controller.addScan(folder, file, "Invoice", key).get("documentId"));
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
        verify(settings, times(2)).requireMode(ScanSettingsController.Mode.PROMPTED);
        verify(jdbc).update("INSERT INTO document_folder_documents(folder_id,document_id,added_by) VALUES (?,?,?) ON CONFLICT(folder_id,document_id) DO NOTHING",
            folder, id, "operator@example.test");
    }
    @Test void repeatedCaptureReturnsExistingDocumentWithoutRequeueing() throws Exception {
        var jdbc = mock(JdbcTemplate.class); var documents = mock(DocumentController.class);
        UUID capture = UUID.randomUUID(), document = UUID.randomUUID();
        var file = new MockMultipartFile("file", "scan.pdf", "application/pdf", "source".getBytes());
        when(jdbc.queryForList("SELECT document_id,sha256,prompted_folder_id FROM scanner_uploads WHERE capture_id=?", capture))
            .thenReturn(List.of(Map.of("document_id", document, "sha256", FileInspection.sha256("source"))));
        var result = new ScannerUploadController(jdbc, documents, mock(ScanSettingsController.class)).upload(file, "MISCELLANEOUS", capture);
        assertEquals(document.toString(), ((Map<?,?>) result.getBody().getData()).get("documentId"));
        verifyNoInteractions(documents);
    }
    @Test void reusedKeyWithDifferentContentIsRejected() {
        var jdbc = mock(JdbcTemplate.class); var documents = mock(DocumentController.class);
        UUID key = UUID.randomUUID();
        when(jdbc.queryForList("SELECT document_id,sha256,prompted_folder_id FROM scanner_uploads WHERE capture_id=?", key))
            .thenReturn(List.of(Map.of("document_id", UUID.randomUUID(), "sha256", "different")));
        var controller = new ScannerUploadController(jdbc, documents, mock(ScanSettingsController.class));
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
        assertSame(response, new ScannerUploadController(jdbc, documents, mock(ScanSettingsController.class)).upload(file, "MISCELLANEOUS", key));
        verify(jdbc).update("INSERT INTO scanner_uploads(capture_id,document_id,sha256,prompted_folder_id) VALUES (?,?,?,?)", key, id, FileInspection.sha256("source"), null);
    }
}
