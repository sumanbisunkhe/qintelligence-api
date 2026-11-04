package com.qpixel.edi.service;

import com.qpixel.edi.dto.ClaimFormData;
import com.qpixel.edi.entity.DocumentType;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;

public interface QuickExtractionService {

    /** Receives realtime extraction progress as a percentage (0-100). */
    @FunctionalInterface
    interface Progress {
        void report(int percent);
    }

    ClaimFormData quickExtract(MultipartFile file, UUID documentId, DocumentType documentType) throws IOException;

    ClaimFormData quickExtract(Path filePath, UUID documentId, DocumentType documentType) throws IOException;

    /**
     * Same as {@link #quickExtract(Path, UUID, DocumentType)} but reports realtime
     * extraction progress through {@code progress}. Implementations that cannot
     * report progress may ignore the callback.
     */
    ClaimFormData quickExtract(Path filePath, UUID documentId, DocumentType documentType, Progress progress) throws IOException;
}
