package com.qpixel.edi.service;

import com.qpixel.edi.dto.ClaimFormData;

import java.util.UUID;

public interface DocumentFieldIndexingService {

    void indexDocument(UUID documentId, ClaimFormData data);
}
