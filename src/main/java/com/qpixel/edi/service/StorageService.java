package com.qpixel.edi.service;

import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;

public interface StorageService {
    Path saveOriginal(MultipartFile file, UUID documentId) throws IOException;
    Path saveExtractedJson(UUID documentId, String json) throws IOException;

    /**
     * Save the reviewed/completed extracted JSON to a dedicated completed file
     * (e.g. {uuid}.json) and return its path.
     */
    Path saveCompletedJson(UUID documentId, String json) throws IOException;

    /**
     * Save compressed (gzip) extracted JSON bytes and return path (e.g. {uuid}.json.gz)
     */
    Path saveCompressedExtractedJson(UUID documentId, byte[] compressedJson) throws IOException;

    /**
     * Delete a stored file if it exists. Blank or null paths are ignored.
     */
    void delete(String path);
}
