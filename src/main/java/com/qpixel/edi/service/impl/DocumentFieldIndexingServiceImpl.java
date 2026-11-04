package com.qpixel.edi.service.impl;

import com.qpixel.edi.dto.ClaimFormData;
import com.qpixel.edi.dto.FieldData;
import com.qpixel.edi.entity.DocumentField;
import com.qpixel.edi.repository.DocumentFieldRepository;
import com.qpixel.edi.service.DocumentFieldIndexingService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class DocumentFieldIndexingServiceImpl implements DocumentFieldIndexingService {

    private final DocumentFieldRepository documentFieldRepository;

    public DocumentFieldIndexingServiceImpl(DocumentFieldRepository documentFieldRepository) {
        this.documentFieldRepository = documentFieldRepository;
    }

    @Override
    @Transactional
    public void indexDocument(UUID documentId, ClaimFormData data) {
        documentFieldRepository.deleteByDocumentId(documentId);
        List<DocumentField> rows = new ArrayList<>();
        if (data != null && data.getFields() != null) {
            for (Map.Entry<String, FieldData> entry : data.getFields().entrySet()) {
                if ("layout".equals(entry.getKey())) continue;
                FieldData field = entry.getValue();
                if (field == null) continue;
                Object value = field.getValue();
                if (value instanceof Map<?, ?> map) {
                    collect(rows, documentId, entry.getKey(), map);
                } else if (value != null) {
                    addRow(rows, documentId, entry.getKey(), value);
                }
            }
        }
        documentFieldRepository.saveAll(rows);
    }

    private void collect(List<DocumentField> rows, UUID documentId, String prefix, Map<?, ?> map) {
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            String path = prefix.isEmpty() ? String.valueOf(entry.getKey()) : prefix + "." + entry.getKey();
            Object value = entry.getValue();
            if (value instanceof Map<?, ?> nested) {
                collect(rows, documentId, path, nested);
            } else if (value != null) {
                addRow(rows, documentId, path, value);
            }
        }
    }

    private void addRow(List<DocumentField> rows, UUID documentId, String path, Object value) {
        String text = value instanceof String s ? s.trim() : String.valueOf(value);
        if (text.isEmpty()) return;
        DocumentField row = new DocumentField();
        row.setDocumentId(documentId);
        row.setFieldPath(path);
        row.setFieldValue(text);
        rows.add(row);
    }
}
