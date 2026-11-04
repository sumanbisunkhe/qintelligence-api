package com.qpixel.edi.repository;

import com.qpixel.edi.entity.DocumentField;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface DocumentFieldRepository extends JpaRepository<DocumentField, Long> {

    void deleteByDocumentId(UUID documentId);
}
