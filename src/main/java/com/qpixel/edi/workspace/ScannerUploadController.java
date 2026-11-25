package com.qpixel.edi.workspace;

import com.qpixel.edi.controller.DocumentController;
import com.qpixel.edi.dto.ApiResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import java.io.IOException;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/scanner")
public class ScannerUploadController {
    private final JdbcTemplate jdbc;
    private final DocumentController documents;
    private final ScanSettingsController settings;
    public ScannerUploadController(JdbcTemplate jdbc, DocumentController documents, ScanSettingsController settings) {
        this.jdbc = jdbc; this.documents = documents; this.settings = settings;
    }
    @GetMapping("/health")
    public Map<String,String> health() { return Map.of("status", "ready"); }

    @PostMapping("/documents") @Transactional(rollbackFor = IOException.class)
    public ResponseEntity<ApiResponse<Object>> upload(@RequestParam MultipartFile file,
            @RequestParam(defaultValue="MISCELLANEOUS") String documentType,
            @RequestHeader("Idempotency-Key") UUID key) throws IOException {
        settings.requireMode(ScanSettingsController.Mode.AUTOMATIC);
        return store(file, documentType, key, null);
    }

    ResponseEntity<ApiResponse<Object>> store(MultipartFile file, String documentType, UUID key, UUID folderId) throws IOException {
        // Serialize retries of the same capture across server instances.
        jdbc.queryForList("SELECT pg_advisory_xact_lock(?)", key.getMostSignificantBits() ^ key.getLeastSignificantBits());
        String hash;
        try (var input = file.getInputStream()) {
            var digest = java.security.MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[65536]; int read;
            while ((read = input.read(buffer)) != -1) digest.update(buffer, 0, read);
            hash = java.util.HexFormat.of().formatHex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
        var existing = jdbc.queryForList("SELECT document_id,sha256,prompted_folder_id FROM scanner_uploads WHERE capture_id=?", key);
        if (!existing.isEmpty()) {
            if (!hash.equals(existing.get(0).get("sha256")) || !java.util.Objects.equals(folderId, existing.get(0).get("prompted_folder_id"))) throw new ResponseStatusException(HttpStatus.CONFLICT, "Capture key already used for different content");
            return ResponseEntity.ok(ApiResponse.success(Map.of("documentId", existing.get(0).get("document_id").toString())));
        }
        var response = documents.upload(file, documentType, null, null);
        var data = (Map<?,?>) response.getBody().getData();
        jdbc.update("INSERT INTO scanner_uploads(capture_id,document_id,sha256,prompted_folder_id) VALUES (?,?,?,?)", key, UUID.fromString(data.get("documentId").toString()), hash, folderId);
        return response;
    }
}
