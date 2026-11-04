package com.qpixel.edi.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.CreationTimestamp;

import java.time.OffsetDateTime;
import java.util.UUID;

@Entity
@Table(name = "document_fields")
@Getter
@Setter
public class DocumentField {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "document_id", nullable = false)
    private UUID documentId;

    @Column(name = "field_path", nullable = false, length = 300)
    private String fieldPath;

    @Column(name = "field_value", nullable = false, columnDefinition = "text")
    private String fieldValue;

    @CreationTimestamp
    @Column(name = "created_at")
    private OffsetDateTime createdAt;
}
