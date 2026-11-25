package com.qpixel.edi.workspace;

import com.qpixel.edi.dto.ApiResponse;
import com.qpixel.edi.repository.CategoryRepository;
import com.qpixel.edi.repository.DocumentRepository;
import java.util.Map;
import java.util.UUID;
import java.nio.file.*;
import java.io.IOException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

@RestController
@RequestMapping("/api/v1/documents")
public class PageCategoryController {
    public record Input(UUID categoryId) {}
    private final DocumentRepository documents;
    private final CategoryRepository categories;
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final AuditService audit;
    private final DocumentEvents events;
    public PageCategoryController(DocumentRepository documents, CategoryRepository categories, JdbcTemplate jdbc, ObjectMapper mapper, AuditService audit, DocumentEvents events) {
        this.documents=documents; this.categories=categories; this.jdbc=jdbc; this.mapper=mapper; this.audit=audit; this.events=events;
    }
    @PatchMapping("/{id}/pages/{page}/category") @Transactional
    public ApiResponse<Object> update(@PathVariable UUID id, @PathVariable int page, @RequestBody Input input) throws IOException {
        jdbc.queryForList("SELECT id FROM documents WHERE id=? FOR UPDATE", id);
        var document=documents.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,"Document not found"));
        if (document.isArchived()) throw new ResponseStatusException(HttpStatus.CONFLICT,"Archived documents cannot be updated");
        if ("VERIFIED".equals(document.getReviewState()) || "PENDING_APPROVAL".equals(document.getReviewState())) throw new ResponseStatusException(HttpStatus.CONFLICT,"Document cannot be updated while approved or pending approval");
        if (document.getJsonPath()==null) throw new ResponseStatusException(HttpStatus.CONFLICT,"Wait for extraction to finish");
        var fields=mapper.readTree(Files.readString(Path.of(document.getJsonPath()))).path("fields");
        if (fields.path("pageReviews").path("value").has(String.valueOf(page)))
            throw new ResponseStatusException(HttpStatus.CONFLICT,"Save this page as a draft before changing its category");
        var pages=fields.path("layout").path("value").path("pages");
        boolean found=false;
        for (var item:pages) if (item.path("page").asInt()==page) found=true;
        if (page<1 || !found) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Document page not found");
        Object result;
        if (input.categoryId()==null) {
            jdbc.update("DELETE FROM document_page_categories WHERE document_id=? AND page=?",id,page);
            result=Map.of("page",page);
        } else {
            var category=categories.findById(input.categoryId()).orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST,"Category not found"));
            if (!category.isActive()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Choose an active category");
            jdbc.update("INSERT INTO document_page_categories(document_id,page,category_id,category_name) VALUES (?,?,?,?) ON CONFLICT(document_id,page) DO UPDATE SET category_id=excluded.category_id, category_name=excluded.category_name",id,page,category.getId(),category.getName());
            result=Map.of("page",page,"category",Map.of("code",category.getId().toString(),"label",category.getName(),"confidence",1,"heading","Manually selected","needsReview",false));
        }
        audit.record("PAGE_CATEGORY_UPDATED",id,Map.of("page",page,"categoryId",input.categoryId()==null ? "" : input.categoryId().toString()));
        events.changed(id); return ApiResponse.success(result);
    }
}
