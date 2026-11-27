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
        var controller = new ScannerUploadController(jdbc, documents, settings, null);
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
            assertEquals(id, controller.addScan(folder, List.of(file), "Invoice", key, null, false).get("documentId"));
            assertEquals(id, controller.addScan(folder, List.of(file), "Invoice", key, null, false).get("documentId"));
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
        when(jdbc.queryForList("SELECT document_id,sha256,prompted_folder_id,merged_into_main FROM scanner_uploads WHERE capture_id=?", capture))
            .thenReturn(List.of(Map.of("document_id", document, "sha256", FileInspection.sha256("source"))));
        var result = new ScannerUploadController(jdbc, documents, mock(ScanSettingsController.class), null).upload(file, "MISCELLANEOUS", capture);
        assertEquals(document.toString(), ((Map<?,?>) result.getBody().getData()).get("documentId"));
        verifyNoInteractions(documents);
    }
    @Test void reusedKeyWithDifferentContentIsRejected() {
        var jdbc = mock(JdbcTemplate.class); var documents = mock(DocumentController.class);
        UUID key = UUID.randomUUID();
        when(jdbc.queryForList("SELECT document_id,sha256,prompted_folder_id,merged_into_main FROM scanner_uploads WHERE capture_id=?", key))
            .thenReturn(List.of(Map.of("document_id", UUID.randomUUID(), "sha256", "different")));
        var controller = new ScannerUploadController(jdbc, documents, mock(ScanSettingsController.class), null);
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
        assertSame(response, new ScannerUploadController(jdbc, documents, mock(ScanSettingsController.class), null).upload(file, "MISCELLANEOUS", key));
        verify(jdbc).update("INSERT INTO scanner_uploads(capture_id,document_id,sha256,prompted_folder_id) VALUES (?,?,?,?)", key, id, FileInspection.sha256("source"), null);
    }

    @Test void supportingCaptureLinksToMainAndRejectsReassignmentOnRetry() throws Exception {
        var jdbc = mock(JdbcTemplate.class);
        var documents = mock(DocumentController.class);
        var scanner = new ScannerUploadController(jdbc, documents, mock(ScanSettingsController.class), null);
        UUID key = UUID.randomUUID(), folder = UUID.randomUUID(), main = UUID.randomUUID(), id = UUID.randomUUID();
        var file = new MockMultipartFile("file", "source".getBytes());
        var lookup = "SELECT document_id,sha256,prompted_folder_id,merged_into_main FROM scanner_uploads WHERE capture_id=?";
        when(jdbc.queryForList(lookup, key)).thenReturn(List.of(), List.of(
                Map.of("document_id", id, "sha256", FileInspection.sha256("source"), "prompted_folder_id", folder)));
        when(jdbc.queryForList(startsWith("SELECT d.document_type_raw"), eq(folder), eq(main)))
                .thenReturn(List.of(Map.of("document_type_raw", "Invoice")));
        when(jdbc.queryForObject("SELECT supporting_document_id FROM documents WHERE id=?", UUID.class, id)).thenReturn(main);
        when(documents.upload(file, "Supporting Document", null, null)).thenReturn(
                ResponseEntity.accepted().body(ApiResponse.success(Map.of("documentId", id.toString()))));
        var context = org.springframework.security.core.context.SecurityContextHolder.getContext();
        context.setAuthentication(new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
                "admin@example.test", "", List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_ADMIN"))));
        try {
            scanner.store(file, "Supporting Document", key, folder, main, false);
            assertEquals(409, assertThrows(ResponseStatusException.class,
                    () -> scanner.store(file, "Supporting Document", key, folder, UUID.randomUUID(), false)).getStatusCode().value());
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
        verify(jdbc).update("UPDATE documents SET supporting_document_id=? WHERE id=?", main, id);
        verify(documents).upload(file, "Supporting Document", null, null);
    }

    @Test void supportingScanMergesOnceAndReturnsTheMainDocumentOnRetry() throws Exception {
        var jdbc = mock(JdbcTemplate.class);
        var documents = mock(DocumentController.class);
        var captures = mock(CaptureController.class);
        var scanner = new ScannerUploadController(jdbc, documents, mock(ScanSettingsController.class), captures);
        UUID key = UUID.randomUUID(), folder = UUID.randomUUID(), main = UUID.randomUUID();
        var file = new MockMultipartFile("file", "source".getBytes());
        when(jdbc.queryForList("SELECT document_id,sha256,prompted_folder_id,merged_into_main FROM scanner_uploads WHERE capture_id=?", key))
                .thenReturn(List.of(), List.of(Map.of("document_id", main, "sha256", FileInspection.sha256("source"),
                        "prompted_folder_id", folder, "merged_into_main", true)));
        when(jdbc.queryForList(startsWith("SELECT d.document_type_raw"), eq(folder), eq(main)))
                .thenReturn(List.of(Map.of("document_type_raw", "Invoice")));
        when(captures.finalizeScans(List.of(file), "Supporting", main)).thenReturn(main);
        var context = org.springframework.security.core.context.SecurityContextHolder.getContext();
        context.setAuthentication(new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
                "admin@example.test", "", List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_ADMIN"))));
        try {
            assertEquals(202, scanner.store(file, "Supporting", key, folder, main, true).getStatusCode().value());
            var replay = scanner.store(file, "Supporting", key, folder, main, true);
            assertEquals(200, replay.getStatusCode().value());
            assertEquals(main.toString(), ((Map<?, ?>) replay.getBody().getData()).get("documentId"));
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
        verify(captures).finalizeScans(List.of(file), "Supporting", main);
        verifyNoInteractions(documents);
    }

    @Test void promptedBatchFinalizesAllScansInOneDocumentInOrder() throws Exception {
        var jdbc = mock(JdbcTemplate.class);
        var documents = mock(DocumentController.class);
        var captures = mock(CaptureController.class);
        var scanner = new ScannerUploadController(jdbc, documents, mock(ScanSettingsController.class), captures);
        UUID key = UUID.randomUUID(), folder = UUID.randomUUID(), document = UUID.randomUUID();
        List<org.springframework.web.multipart.MultipartFile> files = List.of(
                new MockMultipartFile("file", "first".getBytes()), new MockMultipartFile("file", "second".getBytes()));
        when(captures.finalizeScans(files, "Invoice", null)).thenReturn(document);
        var result = scanner.storeBatch(files, "Invoice", key, folder, null, false);
        assertEquals(document.toString(), ((Map<?, ?>) result.getBody().getData()).get("documentId"));
        verify(captures).finalizeScans(files, "Invoice", null);
        verifyNoInteractions(documents);
    }
}
