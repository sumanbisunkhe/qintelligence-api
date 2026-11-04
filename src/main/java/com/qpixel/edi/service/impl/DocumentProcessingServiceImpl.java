package com.qpixel.edi.service.impl;

import com.qpixel.edi.dto.ClaimFormData;
import com.qpixel.edi.dto.DocumentLayout;
import com.qpixel.edi.dto.FieldData;
import com.qpixel.edi.entity.Document;
import com.qpixel.edi.entity.DocumentStatus;
import com.qpixel.edi.entity.DocumentType;
import com.qpixel.edi.repository.DocumentRepository;
import com.qpixel.edi.service.DocumentFieldIndexingService;
import com.qpixel.edi.service.DocumentProcessingService;
import com.qpixel.edi.service.QuickExtractionService;
import com.qpixel.edi.service.StorageService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

@Service
public class DocumentProcessingServiceImpl implements DocumentProcessingService {
    private static final Logger log = LoggerFactory.getLogger(DocumentProcessingServiceImpl.class);
    private static final double REVIEW_THRESHOLD = 0.75;

    private final DocumentRepository documentRepository;
    private final StorageService storageService;
    private final QuickExtractionService quickExtractionService;
    private final DocumentFieldIndexingService fieldIndexingService;
    private final ObjectMapper objectMapper;
    private final SearchablePdfService searchablePdfService;
    @org.springframework.beans.factory.annotation.Autowired
    private com.qpixel.edi.workspace.DocumentEvents documentEvents;
    private void publishChange(UUID id) { if (documentEvents != null) documentEvents.changed(id); }

    public DocumentProcessingServiceImpl(DocumentRepository documentRepository,
                                         StorageService storageService,
                                         QuickExtractionService quickExtractionService,
                                         DocumentFieldIndexingService fieldIndexingService,
                                         ObjectMapper objectMapper,
                                         SearchablePdfService searchablePdfService) {
        this.documentRepository = documentRepository;
        this.storageService = storageService;
        this.quickExtractionService = quickExtractionService;
        this.fieldIndexingService = fieldIndexingService;
        this.objectMapper = objectMapper;
        this.searchablePdfService = searchablePdfService;
    }

    @Override
    public void processAsync(UUID documentId) {
        log.info("Starting async processing for {}", documentId);
        Optional<Document> opt = documentRepository.findById(documentId);
        if (opt.isEmpty()) {
            log.warn("Document {} not found", documentId);
            return;
        }
        Document doc = opt.get();
        try {
            updateStatusAndProgress(doc, DocumentStatus.PREPROCESSING, 1);

            if (doc.getOriginalPath() == null || doc.getOriginalPath().isBlank()) {
                throw new IOException("Document " + documentId + " has no stored original file");
            }

            if(doc.getOriginalSha256()!=null && !doc.getOriginalSha256().equals(com.qpixel.edi.workspace.FileInspection.sha256(Path.of(doc.getOriginalPath()))))
                throw new IOException("Original document integrity check failed");
            QuickExtractionService.Progress progress =
                    percent -> setProgress(documentId, percent);

            // Extract embedded text when available, otherwise OCR the pages in parallel.
            ClaimFormData result = quickExtractionService.quickExtract(
                    Path.of(doc.getOriginalPath()), documentId, doc.getDocumentType(), progress);

            updateStatusAndProgress(doc, DocumentStatus.VALIDATING, 90);
            validateAndDecide(documentId, result);
            setProgress(documentId, 95);

            result.setProcessedAt(OffsetDateTime.now());
            result.setDocumentType(DocumentType.fromValue(result.getDocumentType()).toValue());
            String json = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(result);
            var jsonPath = storageService.saveExtractedJson(documentId, json);
            Path searchablePath = jsonPath.resolveSibling(documentId + "-searchable.pdf");
            boolean searchableReady = false;
            var layoutField = result.getFields().get("layout");
            if (layoutField != null) {
                try {
                    searchablePdfService.write(Path.of(doc.getOriginalPath()),
                            objectMapper.convertValue(layoutField.getValue(), DocumentLayout.class), searchablePath);
                    searchableReady = true;
                } catch (IOException e) {
                    // Plain text and original files remain usable if export fonts are unavailable.
                    log.warn("Searchable PDF export unavailable for {}: {}", documentId, e.getMessage());
                }
            }
            final boolean pdfReady = searchableReady;
            fieldIndexingService.indexDocument(documentId, result);
            // Save onto a fresh entity: the shared `doc` still carries the
            // progress from task start and would clobber the realtime values
            // persisted concurrently by setProgress().
            documentRepository.findById(documentId).ifPresent(fresh -> {
                if (layoutField != null) fresh.setPageCount(objectMapper.convertValue(layoutField.getValue(), DocumentLayout.class).pages().size());
                fresh.setDocumentType(DocumentType.fromValue(result.getDocumentType()));
                fresh.setJsonPath(jsonPath.toString());
                fresh.setMachineJsonPath(jsonPath.toString());
                fresh.setReviewState("PENDING_REVIEW");
                fresh.setSearchablePdfPath(pdfReady ? searchablePath.toString() : null);
                fresh.setStatus(DocumentStatus.fromValue(result.getStatus()));
                fresh.setProgress(100);
                documentRepository.save(fresh);
                publishChange(documentId);
            });
            log.info("Processing finished for {} -> {}", documentId, result.getStatus());
        } catch (IOException ex) {
            log.error("IO error during processing", ex);
            updateStatus(documentId, DocumentStatus.FAILED);
        } catch (Exception ex) {
            log.error("Unexpected error during processing", ex);
            updateStatus(documentId, DocumentStatus.FAILED);
        }
    }

    /**
     * Persist a realtime progress percentage for a document. Called from the OCR
     * worker threads, so it loads a fresh entity instead of mutating the shared
     * one guarded by the outer async task.
     */
    private void setProgress(UUID documentId, int percent) {
        try {
            documentRepository.findById(documentId).ifPresent(d -> {
                d.setProgress(Math.max(0, Math.min(100, percent)));
                documentRepository.save(d);
                publishChange(documentId);
            });
        } catch (Exception ex) {
            log.debug("Could not persist progress {} for {}", percent, documentId, ex);
        }
    }

    private void updateStatusAndProgress(Document doc, DocumentStatus status, int progress) {
        doc.setStatus(status);
        doc.setProgress(progress);
        documentRepository.save(doc);
        publishChange(doc.getId());
    }

    private void validateAndDecide(UUID documentId, ClaimFormData result) {
        double minConfidence = 1.0;
        boolean anyNeedsReview = false;
        for (FieldData field : result.getFields().values()) {
            if (field.isNeedsReview() || field.getConfidence() < REVIEW_THRESHOLD) {
                field.setNeedsReview(true);
                anyNeedsReview = true;
            }
            minConfidence = Math.min(minConfidence, field.getConfidence());
        }
        result.setStatus("REVIEW_REQUIRED"); // Recognition never constitutes human verification.
        log.info("Validation for {}: minConfidence={}, needsReview={}", documentId, minConfidence, anyNeedsReview);
    }

    private void updateStatus(UUID documentId, DocumentStatus status) {
        documentRepository.findById(documentId).ifPresent(fresh -> {
            fresh.setStatus(status);
            documentRepository.save(fresh);
                publishChange(documentId);
        });
    }
}
