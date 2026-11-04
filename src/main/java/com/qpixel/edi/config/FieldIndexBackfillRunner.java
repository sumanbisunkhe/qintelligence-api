package com.qpixel.edi.config;

import com.qpixel.edi.dto.ClaimFormData;
import com.qpixel.edi.entity.Document;
import com.qpixel.edi.repository.DocumentRepository;
import com.qpixel.edi.service.DocumentFieldIndexingService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;

@Component
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name="app.search.backfill",havingValue="true")
public class FieldIndexBackfillRunner implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(FieldIndexBackfillRunner.class);

    private final DocumentRepository documentRepository;
    private final DocumentFieldIndexingService fieldIndexingService;
    private final ObjectMapper objectMapper;

    public FieldIndexBackfillRunner(DocumentRepository documentRepository,
                                    DocumentFieldIndexingService fieldIndexingService,
                                    ObjectMapper objectMapper) {
        this.documentRepository = documentRepository;
        this.fieldIndexingService = fieldIndexingService;
        this.objectMapper = objectMapper;
    }

    @Override
    public void run(ApplicationArguments args) {
        var docs = documentRepository.findAll();
        int indexed = 0;
        for (Document doc : docs) {
            if (doc.getJsonPath() == null || doc.getJsonPath().isBlank()) continue;
            try {
                ClaimFormData data = objectMapper.readValue(Files.readString(Path.of(doc.getJsonPath())), ClaimFormData.class);
                fieldIndexingService.indexDocument(doc.getId(), data);
                indexed++;
            } catch (Exception ex) {
                log.warn("Could not backfill field index for document {}", doc.getId(), ex);
            }
        }
        log.info("Field index backfill completed for {}/{} documents", indexed, docs.size());
    }
}
