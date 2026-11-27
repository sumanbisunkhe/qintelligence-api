package com.qpixel.edi.workspace;

import com.qpixel.edi.controller.DocumentController;
import com.qpixel.edi.auth.DocumentAccess;
import com.qpixel.edi.dto.ApiResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/scanner")
public class ScannerUploadController {
    private final JdbcTemplate jdbc;
    private final DocumentController documents;
    private final ScanSettingsController settings;
    private final CaptureController captures;
    public ScannerUploadController(JdbcTemplate jdbc, DocumentController documents, ScanSettingsController settings, CaptureController captures) {
        this.jdbc = jdbc; this.documents = documents; this.settings = settings; this.captures = captures;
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
        return store(file, documentType, key, folderId, null, false);
    }

    ResponseEntity<ApiResponse<Object>> store(MultipartFile file, String documentType, UUID key, UUID folderId, UUID mainDocumentId, boolean mergeSupporting) throws IOException {
        return storeBatch(List.of(file), documentType, key, folderId, mainDocumentId, mergeSupporting);
    }

    ResponseEntity<ApiResponse<Object>> storeBatch(List<MultipartFile> files, String documentType, UUID key, UUID folderId, UUID mainDocumentId, boolean mergeSupporting) throws IOException {
        // Serialize retries of the same capture across server instances.
        jdbc.queryForList("SELECT pg_advisory_xact_lock(?)", key.getMostSignificantBits() ^ key.getLeastSignificantBits());
        String hash;
        try {
            var digest = java.security.MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[65536];
            for (var file : files) {
                if (files.size() > 1) digest.update(ByteBuffer.allocate(Long.BYTES).putLong(file.getSize()).array());
                try (var input = file.getInputStream()) {
                    int read;
                    while ((read = input.read(buffer)) != -1) digest.update(buffer, 0, read);
                }
            }
            hash = java.util.HexFormat.of().formatHex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
        var existing = jdbc.queryForList("SELECT document_id,sha256,prompted_folder_id,merged_into_main FROM scanner_uploads WHERE capture_id=?", key);
        if (!existing.isEmpty()) {
            var previous = existing.get(0);
            var documentId = (UUID) previous.get("document_id");
            if (!hash.equals(previous.get("sha256")) || !java.util.Objects.equals(folderId, previous.get("prompted_folder_id"))
                    || mergeSupporting != Boolean.TRUE.equals(previous.get("merged_into_main")))
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Capture key already used for a different upload.");
            if (folderId != null) {
                var previousMain = mergeSupporting ? documentId : jdbc.queryForObject(
                        "SELECT supporting_document_id FROM documents WHERE id=?", UUID.class, documentId);
                if (!java.util.Objects.equals(mainDocumentId, previousMain))
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "Capture key already used with a different main document.");
            }
            return ResponseEntity.ok(ApiResponse.success(Map.of("documentId", documentId.toString())));
        }
        if (mainDocumentId != null) {
            var main = jdbc.queryForList("""
                SELECT d.document_type_raw, d.document_type FROM document_folder_documents fd
                JOIN documents d ON d.id=fd.document_id
                WHERE fd.folder_id=? AND d.id=? AND d.archived=false AND d.supporting_document_id IS NULL
                  AND d.original_path IS NOT NULL AND d.capture_state IS DISTINCT FROM 'OPEN'
                """ + (mergeSupporting ? "FOR SHARE OF fd" : "FOR SHARE OF fd, d"), folderId, mainDocumentId);
            if (main.isEmpty() || CaptureController.supporting(java.util.Objects.toString(
                    main.get(0).get("document_type_raw"), java.util.Objects.toString(main.get(0).get("document_type"), ""))))
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose an available main document in this claim case.");
            DocumentAccess.require(jdbc, mainDocumentId);
        }
        if (mergeSupporting || files.size() > 1) {
            var documentId = captures.finalizeScans(files, documentType, mergeSupporting ? mainDocumentId : null);
            if (mainDocumentId != null && !mergeSupporting)
                jdbc.update("UPDATE documents SET supporting_document_id=? WHERE id=?", mainDocumentId, documentId);
            jdbc.update("INSERT INTO scanner_uploads(capture_id,document_id,sha256,prompted_folder_id,merged_into_main) VALUES (?,?,?,?,?)",
                    key, documentId, hash, folderId, mergeSupporting);
            return ResponseEntity.accepted().body(ApiResponse.success(Map.of("documentId", documentId.toString())));
        }
        var response = documents.upload(files.get(0), documentType, null, null);
        var data = (Map<?,?>) response.getBody().getData();
        var documentId = UUID.fromString(data.get("documentId").toString());
        if (mainDocumentId != null)
            jdbc.update("UPDATE documents SET supporting_document_id=? WHERE id=?", mainDocumentId, documentId);
        jdbc.update("INSERT INTO scanner_uploads(capture_id,document_id,sha256,prompted_folder_id) VALUES (?,?,?,?)", key, documentId, hash, folderId);
        return response;
    }
}
