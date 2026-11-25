package com.qpixel.edi.controller;

import com.qpixel.edi.dto.ApiResponse;
import com.qpixel.edi.dto.ClaimFormData;
import com.qpixel.edi.dto.FieldData;
import com.qpixel.edi.dto.PageResponse;
import com.qpixel.edi.entity.Document;
import com.qpixel.edi.entity.DocumentStatus;
import com.qpixel.edi.entity.DocumentType;
import com.qpixel.edi.repository.DocumentFieldRepository;
import com.qpixel.edi.repository.DocumentRepository;
import com.qpixel.edi.service.DocumentFieldIndexingService;
import com.qpixel.edi.service.DocumentProcessingService;
import com.qpixel.edi.service.StorageService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.ObjectMapper;
import com.qpixel.edi.service.DocumentPageCounts;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/documents")
@Slf4j
public class DocumentController {

    private final DocumentRepository documentRepository;
    private final DocumentFieldRepository documentFieldRepository;
    private final StorageService storageService;
    private final DocumentProcessingService processingService;
    private final DocumentFieldIndexingService fieldIndexingService;
    private final ObjectMapper objectMapper;
    private final String baseUrl;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;
    private final com.qpixel.edi.workspace.ProcessingJobs jobs;
    private final com.qpixel.edi.workspace.AuditService audit;
    private final com.qpixel.edi.workspace.ClaimsController claims;
    private final com.qpixel.edi.workspace.FileInspection inspection;
    private final com.qpixel.edi.workspace.ReviewService reviews;

    public DocumentController(DocumentRepository documentRepository,
                              DocumentFieldRepository documentFieldRepository,
                              StorageService storageService,
                              DocumentProcessingService processingService,
                              DocumentFieldIndexingService fieldIndexingService,
                              ObjectMapper objectMapper,
                              @Value("${app.base-url}") String baseUrl,
                              org.springframework.jdbc.core.JdbcTemplate jdbc,
                              com.qpixel.edi.workspace.ProcessingJobs jobs,
                              com.qpixel.edi.workspace.AuditService audit,
                              com.qpixel.edi.workspace.ClaimsController claims,
                              com.qpixel.edi.workspace.FileInspection inspection,
                              com.qpixel.edi.workspace.ReviewService reviews) {
        this.documentRepository = documentRepository;
        this.documentFieldRepository = documentFieldRepository;
        this.storageService = storageService;
        this.processingService = processingService;
        this.fieldIndexingService = fieldIndexingService;
        this.objectMapper = objectMapper;
        this.baseUrl = baseUrl;
        this.jdbc=jdbc; this.jobs=jobs; this.audit=audit; this.claims=claims; this.inspection=inspection; this.reviews=reviews;
    }

    @PostMapping
    @Transactional
    public ResponseEntity<ApiResponse<Object>> upload(@RequestParam("file") MultipartFile file,
                                                       @RequestParam(value = "documentType", defaultValue = "MISCELLANEOUS") String documentType,
                                                       @RequestParam(value = "claimId", required = false) String claimId,
                                                       @RequestParam(value = "chunkIndex", required = false) Integer chunkIndex) throws IOException {
        var inspected=inspection.inspect(file);
        if(documentType.length()>100) throw new IllegalArgumentException("Document type too long");
        UUID id = UUID.randomUUID();
        String resolvedClaimId = id.toString(); // Internal legacy grouping key; no claim case is created.
        int resolvedChunkIndex = 1; // Legacy upload always represents one complete logical document.
        DocumentType parsedType = DocumentType.fromValue(documentType);
        Document doc = new Document(id, parsedType, null, DocumentStatus.QUEUED);
        doc.setPageCount(inspected.pages());
        doc.setDocumentTypeRaw(blankToNull(documentType));
        doc.setDocumentName(com.qpixel.edi.workspace.FileInspection.documentName(file.getOriginalFilename()));
        doc.setClaimId(resolvedClaimId);
        doc.setChunkIndex(resolvedChunkIndex);
        documentRepository.save(doc);

        var path = storageService.saveOriginal(file, id);
        doc.setOriginalPath(path.toString());
        doc.setOriginalSha256(com.qpixel.edi.workspace.FileInspection.sha256(path));
        doc.setPageCount(inspected.pages());
        documentRepository.saveAndFlush(doc);

        jobs.enqueue(id);
        audit.record("PROCESSING_QUEUED",id,Map.of());

        String statusPath = "/api/v1/documents/" + id + "/status";
        String extractedPath = "/api/v1/documents/" + id + "/extracted";
        var body = Map.of(
                "documentId", id.toString(),
                "claimId", resolvedClaimId,
                "chunkIndex", resolvedChunkIndex,
                "status", DocumentStatus.QUEUED.toValue(),
                "statusUrl", baseUrl + statusPath,
                "extractedUrl", baseUrl + extractedPath,
                "claimUrl", baseUrl + "/api/v1/documents/claims/" + resolvedClaimId,
                "claimExtractedUrl", baseUrl + "/api/v1/documents/claims/" + resolvedClaimId + "/extracted"
        );
        return ResponseEntity.accepted()
                .location(URI.create(baseUrl + statusPath))
                .body(ApiResponse.success("Accepted", body));
    }

    public record RenameInput(@jakarta.validation.constraints.NotBlank
                              @jakarta.validation.constraints.Size(max=250) String documentName) {}

    @PatchMapping("/{id}/name")
    @Transactional
    public ResponseEntity<ApiResponse<Document>> rename(@PathVariable UUID id,
            @jakarta.validation.Valid @RequestBody RenameInput input) {
        var existing = documentRepository.findById(id);
        if (existing.isEmpty()) return ResponseEntity.notFound().build();
        String name = input.documentName().strip();
        if (name.codePoints().anyMatch(Character::isISOControl)) {
            throw new org.springframework.web.server.ResponseStatusException(HttpStatus.BAD_REQUEST, "Document name contains invalid characters");
        }
        var document = existing.get();
        if ("PENDING_APPROVAL".equals(document.getReviewState()) || "VERIFIED".equals(document.getReviewState()))
            throw new org.springframework.web.server.ResponseStatusException(HttpStatus.CONFLICT, "Document cannot be renamed while pending or approved");
        document.setDocumentName(name);
        documentRepository.save(document);
        audit.record("DOCUMENT_RENAMED", id, Map.of("documentName", name));
        return ResponseEntity.ok(ApiResponse.success("Document renamed", document));
    }

    @PostMapping("/{id}/retry")
    @Transactional
    public ResponseEntity<ApiResponse<Object>> retry(@PathVariable UUID id) {
        Optional<Document> existing = documentRepository.findById(id);
        if (existing.isEmpty()) return ResponseEntity.notFound().build();
        Document doc = existing.get();
        if (doc.getStatus() != DocumentStatus.FAILED) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(ApiResponse.error(HttpStatus.CONFLICT.value(), "Only failed documents can be retried"));
        }
        if (doc.getOriginalPath() == null || !Files.isRegularFile(Path.of(doc.getOriginalPath()))) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(ApiResponse.error(HttpStatus.CONFLICT.value(), "Original document file is unavailable"));
        }
        doc.setStatus(DocumentStatus.QUEUED);
        doc.setProgress(0);
        documentRepository.save(doc);
        jobs.enqueue(id);
        audit.record("PROCESSING_QUEUED",id,Map.of());
        return ResponseEntity.accepted().body(ApiResponse.success("Retry queued", Map.of("documentId", id.toString())));
    }

    @GetMapping
    public ResponseEntity<ApiResponse<PageResponse<Document>>> list(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String documentType,
            @RequestParam(required = false) String claimId,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String field,
            @RequestParam(required = false) Boolean archived,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(defaultValue = "createdAt") String sortBy,
            @RequestParam(defaultValue = "desc") String sortDirection) {
        log.info("inside list documents: controller");
        if(page<1 || size<1 || size>100 || !java.util.Set.of("createdAt","updatedAt","status","documentType","documentName").contains(sortBy))
            throw new IllegalArgumentException("Invalid pagination or sort field");
        if(q!=null && q.length()>500) throw new IllegalArgumentException("Search is too long");
        int safePage = page - 1;
        Sort sort = Sort.by(Sort.Direction.fromString(sortDirection), sortBy);
        String keyword = blankToNull(q);
        String pattern = keyword == null ? null : "%" + keyword.toLowerCase(Locale.ROOT) + "%";
        DocumentStatus parsedStatus = blankToNull(status) == null ? null : DocumentStatus.fromValue(status);
        String parsedType = blankToNull(documentType);
        String claimFilter = blankToNull(claimId);
        String fieldName = blankToNull(field);
        Boolean archivedFilter = archived;
        UUID approverId = null;
        String viewer = com.qpixel.edi.auth.DocumentAccess.viewer();
        if (viewer != null && !viewer.isBlank()) {
            var ids = jdbc.query("SELECT id FROM app_users WHERE lower(email)=? AND enabled=true", (rs,n) -> rs.getObject("id", UUID.class), viewer.toLowerCase(Locale.ROOT));
            if (!ids.isEmpty()) approverId = ids.get(0);
        }
        Page<Document> result = documentRepository.searchDocuments(
                viewer,
                com.qpixel.edi.auth.DocumentAccess.restrictForwarded(),
                approverId,
                parsedStatus,
                parsedType,
                claimFilter,
                pattern,
                fieldName,
                archivedFilter,
                PageRequest.of(safePage, size, sort));
        for (var document : result.getContent()) {
            var counts = DocumentPageCounts.read(objectMapper, document.getJsonPath(), document.getPageCount());
            document.setPageCount(counts.pages());
            document.setPagesToReview(counts.toReview());
        }
        PageResponse<Document> body = new PageResponse<>(
                result.getContent(), page, size, result.getTotalElements(),
                result.getTotalPages(), page >= result.getTotalPages());
        return ResponseEntity.ok(ApiResponse.success(body));
    }

    /**
     * Option B: one user's multi-chunk claim (e.g. 5 x 10-page PDFs = 50 pages).
     * Returns the chunks in order plus aggregate status/progress so the UI can
     * show "Claim X: 4/5 ready, 72%".
     */
    @GetMapping("/claims/{claimId}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> claimSummary(@PathVariable String claimId) {
        log.info("inside claim summary: controller");
        List<Document> docs = documentRepository.findByClaimIdOrderByChunkIndexAscCreatedAtAsc(claimId);
        if (docs.isEmpty()) return ResponseEntity.notFound().build();
        long ready = docs.stream().filter(d ->
                d.getStatus() == DocumentStatus.COMPLETED || d.getStatus() == DocumentStatus.REVIEW_REQUIRED).count();
        long failed = docs.stream().filter(d -> d.getStatus() == DocumentStatus.FAILED).count();
        int progress = (int) docs.stream()
                .mapToInt(d -> d.getProgress() == null ? 0 : d.getProgress()).average().orElse(0);
        boolean allTerminal = docs.stream().allMatch(d ->
                d.getStatus() == DocumentStatus.COMPLETED
                        || d.getStatus() == DocumentStatus.REVIEW_REQUIRED
                        || d.getStatus() == DocumentStatus.FAILED);
        Map<String, Object> body = new java.util.HashMap<>();
        body.put("claimId", claimId);
        body.put("chunks", docs.size());
        body.put("ready", ready);
        body.put("failed", failed);
        body.put("pending", docs.size() - ready - failed);
        body.put("progress", progress);
        body.put("allTerminal", allTerminal);
        body.put("documents", docs);
        return ResponseEntity.ok(ApiResponse.success(body));
    }

    /**
     * Merged extraction for a whole claim: concatenates each ready chunk's
     * rawText/processedText in chunk order. Returns 409 while any chunk is
     * still processing so callers can poll the claim summary instead.
     */
    @GetMapping(value = "/claims/{claimId}/extracted", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> claimExtracted(@PathVariable String claimId) throws IOException {
        log.info("inside claim extracted: controller");
        List<Document> docs = documentRepository.findByClaimIdOrderByChunkIndexAscCreatedAtAsc(claimId);
        if (docs.isEmpty()) return ResponseEntity.notFound().build();
        List<Document> pending = docs.stream()
                .filter(d -> d.getJsonPath() == null || d.getJsonPath().isBlank())
                .toList();
        if (!pending.isEmpty()) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body("{\"message\":\"Claim extraction not ready yet\",\"ready\":" +
                            (docs.size() - pending.size()) + ",\"chunks\":" + docs.size() + "}");
        }
        StringBuilder rawMerged = new StringBuilder();
        StringBuilder processedMerged = new StringBuilder();
        double confidenceSum = 0;
        int seen = 0;
        String documentType = null;
        List<Object> chunkMeta = new ArrayList<>();
        for (Document doc : docs) {
            ClaimFormData chunk = objectMapper.readValue(Files.readString(Path.of(doc.getJsonPath())), ClaimFormData.class);
            if (documentType == null) documentType = chunk.getDocumentType();
            String raw = textOf(chunk, "rawText");
            String processed = textOf(chunk, "processedText");
            if (!raw.isBlank()) {
                if (rawMerged.length() > 0) rawMerged.append("\n\n");
                rawMerged.append("--- chunk ").append(doc.getChunkIndex()).append(" (").append(doc.getId()).append(") ---\n").append(raw);
            }
            if (!processed.isBlank()) {
                if (processedMerged.length() > 0) processedMerged.append("\n\n");
                processedMerged.append(processed);
            }
            FieldData rawField = chunk.getFields().get("rawText");
            if (rawField != null) confidenceSum += rawField.getConfidence();
            seen++;
            chunkMeta.add(Map.of(
                    "documentId", doc.getId().toString(),
                    "chunkIndex", doc.getChunkIndex() == null ? 0 : doc.getChunkIndex(),
                    "status", doc.getStatus() == null ? "UNKNOWN" : doc.getStatus().toValue()));
        }
        Map<String, Object> merged = new java.util.LinkedHashMap<>();
        merged.put("claimId", claimId);
        merged.put("documentType", documentType);
        merged.put("chunks", docs.size());
        merged.put("averageChunkConfidence", seen == 0 ? 0 : Math.round(confidenceSum / seen * 100) / 100.0);
        merged.put("rawText", rawMerged.toString());
        merged.put("processedText", processedMerged.toString());
        merged.put("chunkDocuments", chunkMeta);
        return ResponseEntity.ok(objectMapper.writeValueAsString(merged));
    }

    private static String textOf(ClaimFormData chunk, String key) {
        if (chunk.getFields() == null) return "";
        FieldData field = chunk.getFields().get(key);
        if (field == null || field.getValue() == null) return "";
        return field.getValue().toString();
    }

    @DeleteMapping
    @Transactional
    public ResponseEntity<ApiResponse<Map<String,Object>>> deleteMany(@RequestParam List<UUID> ids) {
        if(ids.size()>100) throw new IllegalArgumentException("Archive at most 100 documents per request");
        for(UUID id:ids) com.qpixel.edi.auth.DocumentAccess.require(jdbc,id);
        List<UUID> archived=new ArrayList<>();List<UUID> missing=new ArrayList<>();
        for(UUID id:ids) {
            var doc=documentRepository.findById(id);
            if(doc.isEmpty()) missing.add(id);else {archive(doc.get());archived.add(id);}
        }
        return ResponseEntity.ok(ApiResponse.success(Map.of("deleted",archived,"archived",archived,"notFound",missing)));
    }
    @DeleteMapping("/{id}")
    @Transactional
    public ResponseEntity<ApiResponse<Object>> deleteById(@PathVariable UUID id) {
        var doc=documentRepository.findById(id);if(doc.isEmpty()) return ResponseEntity.notFound().build();
        archive(doc.get());return ResponseEntity.ok(ApiResponse.success("Document archived",Map.of("documentId",id)));
    }
    private void archive(Document doc) {
        long key=doc.getId().getMostSignificantBits() ^ doc.getId().getLeastSignificantBits();
        if(!Boolean.TRUE.equals(jdbc.queryForObject("SELECT pg_try_advisory_xact_lock(?)",Boolean.class,key)))
            throw new org.springframework.web.server.ResponseStatusException(HttpStatus.CONFLICT,"Wait for processing to finish before archiving");
        if(doc.getStatus()==DocumentStatus.PREPROCESSING || doc.getStatus()==DocumentStatus.VALIDATING)
            throw new org.springframework.web.server.ResponseStatusException(HttpStatus.CONFLICT,"Wait for processing to finish before archiving");
        doc.setArchived(true);documentRepository.save(doc);
        audit.record("DOCUMENT_ARCHIVED",doc.getId(),Map.of("legalHold",doc.isLegalHold()));
    }

    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<Document>> getById(@PathVariable UUID id) {
        log.info("inside get document: controller");
        return documentRepository.findById(id)
                .map(doc -> ResponseEntity.ok(ApiResponse.success(doc)))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @GetMapping(value = "/{id}/pages/{page}/image", produces = "image/png")
    public ResponseEntity<byte[]> pageImage(@PathVariable UUID id, @PathVariable int page) throws IOException {
        var existing = documentRepository.findById(id);
        if (existing.isEmpty() || page < 1) return ResponseEntity.notFound().build();
        String path = existing.get().getOriginalPath();
        if (path == null || !Files.isRegularFile(Path.of(path))) return ResponseEntity.notFound().build();
        java.awt.image.BufferedImage image;
        if (path.toLowerCase(Locale.ROOT).endsWith(".pdf")) {
            try (var pdf = org.apache.pdfbox.pdmodel.PDDocument.load(Path.of(path).toFile())) {
                if (page > pdf.getNumberOfPages()) return ResponseEntity.notFound().build();
                image = new org.apache.pdfbox.rendering.PDFRenderer(pdf).renderImageWithDPI(page - 1, 120);
            }
        } else {
            if (page != 1) return ResponseEntity.notFound().build();
            image = javax.imageio.ImageIO.read(Path.of(path).toFile());
            if (image == null) return ResponseEntity.notFound().build();
        }
        var output = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(image, "png", output);
        return ResponseEntity.ok().contentType(MediaType.IMAGE_PNG)
                .cacheControl(org.springframework.http.CacheControl.noStore())
                .body(output.toByteArray());
    }

    @GetMapping("/{id}/searchable")
    public ResponseEntity<org.springframework.core.io.Resource> searchable(@PathVariable UUID id) throws IOException {
        var existing = documentRepository.findById(id);
        if (existing.isEmpty()) return ResponseEntity.notFound().build();
        String path = existing.get().getSearchablePdfPath();
        if (path == null || !Files.isRegularFile(Path.of(path)))
            return ResponseEntity.status(HttpStatus.CONFLICT).build();
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_PDF)
                .header("Content-Disposition", "inline; filename=\"" + id + "-searchable.pdf\"")
                .contentLength(Files.size(Path.of(path)))
                .body(new org.springframework.core.io.FileSystemResource(Path.of(path)));
    }

    @GetMapping("/{id}/layout")
    public ResponseEntity<Object> layout(@PathVariable UUID id) throws IOException {
        var data = readExtraction(id);
        if (data == null) return ResponseEntity.notFound().build();
        var field = data.getFields().get("layout");
        return field == null ? ResponseEntity.status(HttpStatus.CONFLICT).build()
                : ResponseEntity.ok(field.getValue());
    }

    @GetMapping(value = "/{id}/text", produces = "text/plain;charset=UTF-8")
    public ResponseEntity<String> text(@PathVariable UUID id) throws IOException {
        var data = readExtraction(id);
        if (data == null) return ResponseEntity.notFound().build();
        String text = textOf(data, "reviewedText");
        if (text.isEmpty()) text = textOf(data, "layoutText");
        if (text.isEmpty()) text = textOf(data, "rawText");
        return ResponseEntity.ok().header("Content-Disposition", "attachment; filename=\"" + id + ".txt\"")
                .body(text);
    }

    private ClaimFormData readExtraction(UUID id) throws IOException {
        var existing = documentRepository.findById(id);
        if (existing.isEmpty() || existing.get().getJsonPath() == null) return null;
        return objectMapper.readValue(Files.readString(Path.of(existing.get().getJsonPath())), ClaimFormData.class);
    }

    @GetMapping("/{id}/original")
    public ResponseEntity<org.springframework.core.io.Resource> original(@PathVariable UUID id) {
        log.info("inside get original document: controller");
        Optional<Document> opt = documentRepository.findById(id);
        if (opt.isEmpty()) return ResponseEntity.notFound().build();
        Document doc = opt.get();
        String path = doc.getOriginalPath();
        if (path == null || path.isBlank()) return ResponseEntity.notFound().build();
        try {
            if(doc.getOriginalSha256()!=null && !doc.getOriginalSha256().equals(com.qpixel.edi.workspace.FileInspection.sha256(Path.of(path))))
                throw new org.springframework.web.server.ResponseStatusException(HttpStatus.CONFLICT,"Original integrity verification failed");
            MediaType contentType = mediaTypeFor(path);
            return ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore()).contentType(contentType)
                    .contentLength(Files.size(Path.of(path))).body(new org.springframework.core.io.FileSystemResource(Path.of(path)));
        } catch (IOException e) {
            log.warn("Could not read original {} for document {}", path, id, e);
            return ResponseEntity.notFound().build();
        }
    }

    private static MediaType mediaTypeFor(String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".png")) return MediaType.IMAGE_PNG;
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return MediaType.IMAGE_JPEG;
        if (lower.endsWith(".gif")) return MediaType.IMAGE_GIF;
        if (lower.endsWith(".webp")) return MediaType.parseMediaType("image/webp");
        if (lower.endsWith(".tif") || lower.endsWith(".tiff")) return MediaType.parseMediaType("image/tiff");
        if (lower.endsWith(".pdf")) return MediaType.parseMediaType("application/pdf");
        return MediaType.APPLICATION_OCTET_STREAM;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    @GetMapping("/{id}/status")
    public ResponseEntity<ApiResponse<Map<String, Object>>> status(@PathVariable UUID id) {
        log.info("inside check status: controller");
        Optional<Document> d = documentRepository.findById(id);
        if (d.isEmpty()) return ResponseEntity.notFound().build();
        Document doc = d.get();
        Map<String, Object> body = new java.util.HashMap<>();
        body.put("documentId", doc.getId().toString());
        body.put("status", doc.getStatus().toValue());
        body.put("progress", doc.getProgress() == null ? 0 : doc.getProgress());
        body.put("documentName", doc.getDocumentName());
        body.put("originalPath", doc.getOriginalPath());
        body.put("jsonPath", doc.getJsonPath());
        body.put("completedPath", doc.getCompletedPath());
        body.put("searchablePdfPath", doc.getSearchablePdfPath());
        return ResponseEntity.ok(ApiResponse.success(body));
    }

    @PutMapping("/{id}/complete")
    public ResponseEntity<ApiResponse<Object>> complete(@PathVariable UUID id,
            @RequestHeader("If-Match") long expectedVersion,@RequestBody ClaimFormData result) throws IOException {
        var doc=reviews.save(id,expectedVersion,"VERIFIED",null,result);
        return ResponseEntity.ok(ApiResponse.success("Document verified",Map.of("documentId",id,"reviewVersion",doc.getReviewVersion(),"status",doc.getStatus())));
    }

    @GetMapping(value = "/{id}/extracted", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> extracted(@PathVariable UUID id) throws IOException {
        log.info("inside extracted: controller");
        Optional<Document> d = documentRepository.findById(id);
        if (d.isEmpty()) return ResponseEntity.notFound().build();
        Document doc = d.get();
        if (doc.getJsonPath() == null || doc.getJsonPath().isBlank()) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body("{\"message\":\"Extraction not ready yet\"}");
        }
        String json = Files.readString(Path.of(doc.getJsonPath()));
        // Older extractions already contain page text and coordinates; classify those on read.
        var root = objectMapper.readTree(json);
        var layoutNode = root.path("fields").path("layout").path("value");
        if (layoutNode.isObject() && layoutNode.path("pages").isArray()) {
            var layout = objectMapper.treeToValue(layoutNode, com.qpixel.edi.dto.DocumentLayout.class);
            var categorized = new com.qpixel.edi.dto.DocumentLayout(layout.coordinateSystem(), com.qpixel.edi.service.impl.PageCategoryClassifier.classifyPages(layout.pages()));
            ((tools.jackson.databind.node.ObjectNode) layoutNode).set("pages", objectMapper.valueToTree(categorized.pages()));
            json = objectMapper.writeValueAsString(root);
        }
        var assignments = jdbc.queryForList("SELECT page, category_id, category_name FROM document_page_categories WHERE document_id=?", id);
        for (String key : List.of("layout", "reviewedLayout")) {
            var pages = root.path("fields").path(key).path("value").path("pages");
            for (var page : pages) for (var assigned : assignments) {
                if (page.path("page").asInt() == ((Number) assigned.get("page")).intValue()) {
                    ((tools.jackson.databind.node.ObjectNode) page).set("category", objectMapper.valueToTree(Map.of(
                        "code", assigned.get("category_id").toString(), "label", assigned.get("category_name"),
                        "confidence", 1, "heading", "Manually selected", "needsReview", false)));
                }
            }
        }
        var approvalFeedback = jdbc.queryForList("SELECT page,comment,actor,updated_at FROM document_approval_page_feedback WHERE document_id=? ORDER BY page", id);
        if (!approvalFeedback.isEmpty()) {
            var feedback = new LinkedHashMap<String,Object>();
            for (var item : approvalFeedback) feedback.put(item.get("page").toString(), Map.of("comment", item.get("comment"), "actor", item.get("actor"), "updatedAt", item.get("updated_at").toString()));
            ((tools.jackson.databind.node.ObjectNode) root.path("fields")).set("approvalPageFeedback", objectMapper.valueToTree(Map.of("value", feedback, "confidence", 1)));
        }
        return ResponseEntity.ok(objectMapper.writeValueAsString(root));
    }
}
