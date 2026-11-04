package com.qpixel.edi.service;

import java.util.UUID;

public interface DocumentProcessingService {
    void processAsync(UUID documentId);
}
