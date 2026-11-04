package com.qpixel.edi.entity;

import jakarta.persistence.*;
import java.util.UUID;
import org.hibernate.annotations.Immutable;

/** Read-only mapping for custody-scoped document searches. Transfers are written through JDBC. */
@Entity @Table(name="document_custody") @Immutable
public class DocumentCustody {
    @Id @Column(name="document_id") private UUID documentId;
    private String holder;
}
