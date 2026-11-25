package com.qpixel.edi.repository;

import com.qpixel.edi.entity.Document;
import com.qpixel.edi.entity.DocumentStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

public interface DocumentRepository extends JpaRepository<Document, UUID> {

    @Query("""
            SELECT d FROM Document d
            WHERE d.claimId = :claimId
            ORDER BY d.chunkIndex ASC, d.createdAt ASC
            """)
    List<Document> findByClaimIdOrderByChunkIndexAscCreatedAtAsc(@Param("claimId") String claimId);

    long countByClaimId(String claimId);

    @Query("""
            SELECT d FROM Document d
            WHERE (:archived IS NULL OR d.archived = :archived)
              AND (:restrictForwarded = false OR d.forwardedForReview = false)
              AND (:viewer IS NULL OR EXISTS (SELECT 1 FROM DocumentCustody custody WHERE custody.documentId=d.id AND LOWER(custody.holder)=:viewer)
                   OR (d.reviewState = 'PENDING_APPROVAL' AND (d.approverUserId = :approverId OR LOWER(d.approvalSubmittedBy) = :viewer)))
              AND (:status IS NULL OR d.status = :status)
              AND (:documentType IS NULL OR LOWER(d.documentTypeRaw) = LOWER(CAST(:documentType AS string))
                   OR (d.documentTypeRaw IS NULL AND LOWER(CAST(d.documentType AS string)) = LOWER(CAST(:documentType AS string))))
              AND (:claimId IS NULL OR d.claimId = :claimId)
              AND (:q IS NULL
                   OR (:field IS NOT NULL
                       AND EXISTS (SELECT 1 FROM DocumentField df
                                   WHERE df.documentId = d.id
                                     AND df.fieldPath = :field
                                     AND LOWER(df.fieldValue) LIKE :q))
                   OR (:field IS NULL
                       AND (LOWER(CAST(d.status AS string)) LIKE :q
                            OR LOWER(CAST(d.documentType AS string)) LIKE :q
                            OR LOWER(CAST(d.id AS string)) LIKE :q
                            OR LOWER(d.documentName) LIKE :q
                            OR LOWER(d.claimId) LIKE :q
                            OR EXISTS (SELECT 1 FROM DocumentField df
                                       WHERE df.documentId = d.id
                                         AND LOWER(df.fieldValue) LIKE :q))))
            """)
    Page<Document> searchDocuments(@Param("viewer") String viewer,
                                    @Param("restrictForwarded") boolean restrictForwarded,
                                    @Param("approverId") UUID approverId,
                                    @Param("status") DocumentStatus status,
                                    @Param("documentType") String documentType,
                                    @Param("claimId") String claimId,
                                    @Param("q") String q,
                                    @Param("field") String field,
                                    @Param("archived") Boolean archived,
                                    Pageable pageable);
}
