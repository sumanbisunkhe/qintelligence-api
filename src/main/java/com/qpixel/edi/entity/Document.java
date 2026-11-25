package com.qpixel.edi.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.OffsetDateTime;
import java.util.UUID;

@Entity
@Table(name = "documents")
@Getter
@Setter
@AllArgsConstructor
@RequiredArgsConstructor
public class Document {
    @Id
    private UUID id;

    @Enumerated(EnumType.STRING)
    @Column(name = "document_type", length = 50)
    private DocumentType documentType;

    /** The original document type string supplied by the client, stored as-is. */
    @Column(name = "document_type_raw", length = 100)
    private String documentTypeRaw;

    @Column(name = "document_name", length = 255)
    private String documentName;

    @Column(name = "original_path", length = 550)
    private String originalPath;

    @Column(name = "json_path", length = 550)
    private String jsonPath;

    @Column(name = "searchable_pdf_path", length = 550)
    private String searchablePdfPath;

    @Column(name = "completed_path", length = 550)
    private String completedPath;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", length = 30)
    private DocumentStatus status;

    /**
     * Groups chunked uploads that belong to one user's claim (e.g. 5 x 10-page
     * PDFs making one 50-page claim). All chunks share the same claimId; a
     * standalone upload gets an auto-generated one so every document belongs
     * to exactly one claim.
     */
    @Column(name = "claim_id", length = 100)
    private String claimId;

    @Column(name = "supporting_document_id")
    private UUID supportingDocumentId;

    /** 1-based order of this chunk inside its claim, for merged extraction. */
    @Column(name = "chunk_index")
    private Integer chunkIndex;

    /** 0-100 realtime progress of text extraction/processing, for the UI. */
    @Column(name = "progress")
    private Integer progress;

    @Column(name = "created_at")
    @CreationTimestamp
    private OffsetDateTime createdAt;

    @Column(name = "updated_at")
    @UpdateTimestamp
    private OffsetDateTime updatedAt;

    @Column(name = "original_sha256", length = 64)
    private String originalSha256;
    @com.fasterxml.jackson.annotation.JsonIgnore
    @Column(name = "machine_json_path", length = 550)
    private String machineJsonPath;
    @Column(name = "review_state", length = 30)
    private String reviewState = "PENDING_REVIEW";
    @Column(name = "forwarded_for_review", nullable = false)
    private boolean forwardedForReview;
    @Column(name = "review_version")
    private long reviewVersion;
    @Column(name = "approver_user_id")
    private UUID approverUserId;
    @Column(name = "approval_submitted_by", length = 254)
    private String approvalSubmittedBy;
    @Column(name = "page_count")
    private Integer pageCount;

    @jakarta.persistence.Transient
    private Integer pagesToReview;
    @Column(name = "archived", nullable = false)
    private boolean archived;
    @Column(name = "legal_hold", nullable = false)
    private boolean legalHold;
    @Column(name = "retention_until")
    private OffsetDateTime retentionUntil;
    @Column(name = "capture_version")
    private long captureVersion;
    @Column(name = "capture_state", length = 20)
    private String captureState = "FINALIZED";

    public Document(UUID id, DocumentType documentType, String originalPath, DocumentStatus status) {
        this.id = id;
        this.documentType = documentType;
        this.originalPath = originalPath;
        this.status = status;
    }
}
