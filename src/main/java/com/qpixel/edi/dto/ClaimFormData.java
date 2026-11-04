package com.qpixel.edi.dto;

import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.Map;

public class ClaimFormData {
    private String documentId;
    private String documentType;
    private String status;
    private OffsetDateTime processedAt;
    private Map<String, FieldData> fields = new HashMap<>();

    public String getDocumentId() { return documentId; }
    public void setDocumentId(String documentId) { this.documentId = documentId; }

    public String getDocumentType() { return documentType; }
    public void setDocumentType(String documentType) { this.documentType = documentType; }

    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }

    public OffsetDateTime getProcessedAt() { return processedAt; }
    public void setProcessedAt(OffsetDateTime processedAt) { this.processedAt = processedAt; }

    public Map<String, FieldData> getFields() { return fields; }
    public void setFields(Map<String, FieldData> fields) { this.fields = fields; }
}
