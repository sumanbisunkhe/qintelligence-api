package com.qpixel.edi.workspace;

import com.qpixel.edi.auth.DocumentAccess;
import com.qpixel.edi.entity.Document;
import com.qpixel.edi.repository.DocumentRepository;
import com.qpixel.edi.service.DocumentPageCounts;
import tools.jackson.databind.ObjectMapper;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.util.*;
import java.io.IOException;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/file-folders")
public class FileFolderController {
    private final JdbcTemplate jdbc;
    private final DocumentRepository documents;
    private final AuditService audit;
    private final ObjectMapper objectMapper;
    private final ScanSettingsController settings;
    private final ScannerUploadController scanner;

    public FileFolderController(JdbcTemplate jdbc, DocumentRepository documents, AuditService audit, ObjectMapper objectMapper,
                                ScanSettingsController settings, ScannerUploadController scanner) {
        this.jdbc = jdbc; this.documents = documents; this.audit = audit; this.objectMapper = objectMapper;
        this.settings = settings; this.scanner = scanner;
    }

    public record CreateFolder(@NotBlank @Size(max=120) String name) {}
    public record AddDocuments(@NotEmpty @Size(max=100) List<UUID> documentIds) {}

    @GetMapping
    public List<Map<String,Object>> list(@RequestParam(defaultValue = "") String q) {
        String pattern = searchPattern(q);
        String viewer = DocumentAccess.viewer();
        if(viewer==null) return jdbc.queryForList("SELECT f.id,f.name,f.created_by,f.created_at,f.updated_at,count(CASE WHEN d.archived=false" + DocumentAccess.forwardedFilter() + " THEN fd.document_id END) AS document_count FROM document_folders f LEFT JOIN document_folder_documents fd ON fd.folder_id=f.id LEFT JOIN documents d ON d.id=fd.document_id WHERE lower(f.name) LIKE lower(?) ESCAPE '!' GROUP BY f.id ORDER BY lower(f.name)", pattern);
        if (viewer.isBlank()) return List.of();
        return jdbc.queryForList("""
                SELECT f.id,f.name,f.created_by,f.created_at,f.updated_at,count(*) AS document_count
                FROM document_folders f JOIN document_folder_documents fd ON fd.folder_id=f.id
                JOIN documents d ON d.id=fd.document_id
                WHERE lower(f.name) LIKE lower(?) ESCAPE '!' AND d.archived=false AND
                """ + DocumentAccess.VISIBLE_DOCUMENT + " GROUP BY f.id ORDER BY lower(f.name)", pattern, viewer, viewer, viewer);
    }

    @PostMapping
    @Transactional
    public Map<String,Object> create(@Valid @RequestBody CreateFolder input) {
        String name = input.name().strip();
        if (name.isBlank()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Folder name is required");
        UUID id = UUID.randomUUID();
        try {
            jdbc.update("INSERT INTO document_folders(id,name,created_by) VALUES (?,?,?)",id,name,audit.actor());
        } catch (org.springframework.dao.DuplicateKeyException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,"A folder with this name already exists");
        }
        audit.record("DOCUMENT_FOLDER_CREATED",id,Map.of("name",name));
        return folder(id);
    }

    @PutMapping("/{folderId}")
    @Transactional
    public Map<String,Object> rename(@PathVariable UUID folderId,@Valid @RequestBody CreateFolder input) {
        requireFolder(folderId);
        String name=input.name().strip();
        if(name.isBlank()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Folder name is required");
        try {
            jdbc.update("UPDATE document_folders SET name=?,updated_at=now() WHERE id=?",name,folderId);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,"A folder with this name already exists");
        }
        audit.record("DOCUMENT_FOLDER_RENAMED",folderId,Map.of("name",name));
        return folder(folderId);
    }

    @DeleteMapping("/{folderId}")
    @Transactional
    public void delete(@PathVariable UUID folderId) {
        requireFolder(folderId);
        jdbc.update("DELETE FROM document_folders WHERE id=?",folderId);
        audit.record("DOCUMENT_FOLDER_DELETED",folderId,Map.of());
    }

    @GetMapping("/{folderId}/documents")
    public List<Map<String,Object>> documents(@PathVariable UUID folderId) {
        requireFolder(folderId);
        return visibleDocuments(folderId);
    }

    private List<Map<String,Object>> visibleDocuments(UUID folderId) {
        String viewer=DocumentAccess.viewer();
        String query="SELECT d.id,d.document_name AS \"documentName\",d.document_type AS \"documentType\",d.document_type_raw AS \"documentTypeRaw\",d.json_path,d.status,d.review_state AS \"reviewState\",d.review_version AS \"reviewVersion\",d.page_count AS \"pageCount\",d.created_at AS \"createdAt\",d.updated_at AS \"updatedAt\",d.captured_by AS \"capturedBy\",d.capture_state AS \"captureState\",d.progress,d.supporting_document_id AS \"mainDocumentId\",(d.supporting_document_id IS NULL AND d.original_path IS NOT NULL AND d.capture_state IS DISTINCT FROM 'OPEN') AS \"availableAsMain\",fd.added_by AS \"addedBy\",fd.added_at AS \"addedAt\" FROM document_folder_documents fd JOIN documents d ON d.id=fd.document_id WHERE fd.folder_id=? AND d.archived=false" + DocumentAccess.forwardedFilter();
        var order = " ORDER BY fd.added_at DESC,d.document_name";
        var rows = viewer == null
                ? jdbc.queryForList(query + order, folderId)
                : jdbc.queryForList(query + " AND " + DocumentAccess.VISIBLE_DOCUMENT + order, folderId, viewer, viewer, viewer);
        for (var row : rows) {
            var counts = DocumentPageCounts.read(objectMapper, (String) row.remove("json_path"), (Integer) row.get("pageCount"));
            row.put("pageCount", counts.pages());
            row.put("pagesToReview", counts.toReview());
        }
        return rows;
    }

    @GetMapping("/{folderId}/available-documents")
    @Transactional
    public List<Map<String,Object>> availableDocuments(@PathVariable UUID folderId,
                                                       @RequestParam(defaultValue = "") String q) {
        settings.requireMode(ScanSettingsController.Mode.AUTOMATIC);
        requireFolder(folderId);
        if (q.length() > 250) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Search is too long");
        String viewer = DocumentAccess.viewer();
        String sql = """
                SELECT d.id, d.document_name AS "documentName", d.document_type_raw AS "documentTypeRaw",
                       d.document_type AS "documentType", d.status, d.review_state AS "reviewState"
                FROM documents d
                WHERE d.archived=false AND (d.capture_state IS NULL OR d.capture_state <> 'OPEN')
                  AND NOT EXISTS (SELECT 1 FROM document_folder_documents fd WHERE fd.document_id=d.id)
                  AND (lower(d.document_name) LIKE lower(?) ESCAPE '!'
                       OR lower(CAST(d.id AS varchar)) LIKE lower(?) ESCAPE '!')
                """ + DocumentAccess.forwardedFilter();
        String order = " ORDER BY d.updated_at DESC, d.id LIMIT 100";
        String pattern = searchPattern(q);
        return viewer == null
                ? jdbc.queryForList(sql + order, pattern, pattern)
                : jdbc.queryForList(sql + " AND " + DocumentAccess.VISIBLE_DOCUMENT + order, pattern, pattern, viewer, viewer, viewer);
    }

    @PostMapping("/{folderId}/existing-documents")
    @Transactional
    public Map<String,Object> addExisting(@PathVariable UUID folderId, @Valid @RequestBody AddDocuments input) {
        settings.requireMode(ScanSettingsController.Mode.AUTOMATIC);
        return add(folderId, input);
    }

    @PostMapping("/{folderId}/scans")
    @Transactional(rollbackFor = IOException.class)
    public Map<String,Object> addScan(@PathVariable UUID folderId, @RequestParam("file") List<MultipartFile> files,
                                      @RequestParam String documentType, @RequestHeader("Idempotency-Key") UUID key,
                                      @RequestParam(required = false) UUID mainDocumentId,
                                      @RequestParam(defaultValue = "false") boolean mergeSupporting) throws IOException {
        settings.requireMode(ScanSettingsController.Mode.PROMPTED);
        requireFolder(folderId);
        if (jdbc.queryForObject("SELECT count(*) FROM document_types WHERE name=? AND is_active=true", Long.class, documentType) == 0)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose an active document type.");
        if (CaptureController.supporting(documentType) && mainDocumentId == null)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose a main document for the supporting scan.");
        if (!CaptureController.supporting(documentType) && mainDocumentId != null)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Only supporting scans can link to a main document.");
        if (mergeSupporting && mainDocumentId == null)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose a main document to merge the supporting scan.");
        if (files.isEmpty())
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Scan at least one document.");
        var response = files.size() > 1
                ? scanner.storeBatch(files, documentType, key, folderId, mainDocumentId, mergeSupporting)
                : mainDocumentId == null ? scanner.store(files.get(0), documentType, key, folderId)
                : scanner.store(files.get(0), documentType, key, folderId, mainDocumentId, mergeSupporting);
        var data = (Map<?,?>) response.getBody().getData();
        UUID id = UUID.fromString(data.get("documentId").toString());
        // A replay confirms the original upload without reattaching a subsequently removed document.
        if (response.getStatusCode() != HttpStatus.OK && !mergeSupporting) {
            jdbc.update("UPDATE documents SET captured_by=? WHERE id=?", audit.actor(), id);
            attach(folderId, id);
            audit.record("DOCUMENTS_ADDED_TO_FOLDER", folderId, Map.of("documentIds", List.of(id)));
        }
        return Map.of("documentId", id);
    }

    private static String searchPattern(String q) {
        return "%" + q.strip().replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
    }

    @PostMapping("/{folderId}/documents")
    @Transactional
    public Map<String,Object> add(@PathVariable UUID folderId,@Valid @RequestBody AddDocuments input) {
        requireFolder(folderId);
        var distinct=new LinkedHashSet<>(input.documentIds());
        if(distinct.size()>100) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Add at most 100 documents at a time");
        for(UUID id:distinct.stream().sorted().toList()) {
            // Lock in a stable order so concurrent adds cannot assign one document twice.
            if (jdbc.queryForList("SELECT id FROM documents WHERE id=? FOR UPDATE", id).isEmpty())
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Document not found");
            DocumentAccess.require(jdbc,id);
            Document document=documents.findById(id).orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Document not found"));
            if(document.isArchived()) throw new ResponseStatusException(HttpStatus.CONFLICT,"Archived documents cannot be added to a folder");
            if (jdbc.queryForObject("SELECT count(*) FROM document_folder_documents WHERE document_id=? AND folder_id<>?", Long.class, id, folderId) > 0)
                throw new ResponseStatusException(HttpStatus.CONFLICT, "A selected document already belongs to another claim case.");
            attach(folderId, id);
        }
        audit.record("DOCUMENTS_ADDED_TO_FOLDER",folderId,Map.of("documentIds",distinct));
        return Map.of("folderId",folderId,"documents",visibleDocuments(folderId));
    }

    private void attach(UUID folderId, UUID documentId) {
        jdbc.update("INSERT INTO document_folder_documents(folder_id,document_id,added_by) VALUES (?,?,?) ON CONFLICT(folder_id,document_id) DO NOTHING",
                folderId, documentId, audit.actor());
        jdbc.update("UPDATE document_folders SET updated_at=now() WHERE id=?", folderId);
    }

    @DeleteMapping("/{folderId}/documents/{documentId}")
    @Transactional
    public Map<String,Object> remove(@PathVariable UUID folderId,@PathVariable UUID documentId) {
        requireFolder(folderId); DocumentAccess.require(jdbc,documentId);
        jdbc.update("DELETE FROM document_folder_documents WHERE folder_id=? AND document_id=?",folderId,documentId);
        jdbc.update("UPDATE document_folders SET updated_at=now() WHERE id=?",folderId);
        audit.record("DOCUMENT_REMOVED_FROM_FOLDER",folderId,Map.of("documentId",documentId));
        return Map.of("folderId",folderId,"documents",visibleDocuments(folderId));
    }

    private void requireFolder(UUID id) {
        String viewer = DocumentAccess.viewer();
        boolean visible = viewer == null
                ? !jdbc.queryForList("SELECT id FROM document_folders WHERE id=?", id).isEmpty()
                : !viewer.isBlank() && !jdbc.queryForList("""
                        SELECT fd.folder_id FROM document_folder_documents fd
                        JOIN documents d ON d.id=fd.document_id
                        WHERE fd.folder_id=? AND d.archived=false AND
                        """ + DocumentAccess.VISIBLE_DOCUMENT + " LIMIT 1", id, viewer, viewer, viewer).isEmpty();
        if (!visible) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Folder not found");
    }
    private Map<String,Object> folder(UUID id) {
        var rows=jdbc.queryForList("SELECT f.id,f.name,f.created_by,f.created_at,f.updated_at,(SELECT count(*) FROM document_folder_documents fd WHERE fd.folder_id=f.id) AS document_count FROM document_folders f WHERE f.id=?",id);
        if(rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Folder not found");
        return rows.get(0);
    }
}
