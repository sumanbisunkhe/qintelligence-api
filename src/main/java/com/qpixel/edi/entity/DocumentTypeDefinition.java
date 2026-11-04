package com.qpixel.edi.entity;

import jakarta.persistence.*;
import java.time.OffsetDateTime;
import java.util.UUID;
import lombok.Getter;
import lombok.Setter;

@Entity @Table(name="document_types") @Getter @Setter
public class DocumentTypeDefinition {
    @Id private UUID id;
    @Column(nullable=false,length=100) private String name;
    @Column(nullable=false,length=2000) private String description;
    @Column(name="is_active",nullable=false) private boolean isActive;
    @Column(name="created_at",nullable=false,updatable=false) private OffsetDateTime createdAt;
    @Column(name="updated_at",nullable=false) private OffsetDateTime updatedAt;
    @PrePersist void createTimestamps() { if (id==null) id=UUID.randomUUID(); createdAt=OffsetDateTime.now(java.time.ZoneOffset.UTC).truncatedTo(java.time.temporal.ChronoUnit.MICROS); updatedAt=createdAt; }
    @PreUpdate void updateTimestamp() { updatedAt=OffsetDateTime.now(java.time.ZoneOffset.UTC).truncatedTo(java.time.temporal.ChronoUnit.MICROS); }
}
