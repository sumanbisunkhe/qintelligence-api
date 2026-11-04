package com.qpixel.edi.workspace;

import com.qpixel.edi.entity.*;
import com.qpixel.edi.repository.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PageCategoryControllerTest {
    @TempDir Path directory;
    final DocumentRepository documents=mock(DocumentRepository.class);
    final CategoryRepository categories=mock(CategoryRepository.class);
    final JdbcTemplate jdbc=mock(JdbcTemplate.class);
    final AuditService audit=mock(AuditService.class);
    final DocumentEvents events=mock(DocumentEvents.class);
    final PageCategoryController controller=new PageCategoryController(documents,categories,jdbc,new ObjectMapper(),audit,events);
    final UUID id=UUID.randomUUID(), categoryId=UUID.randomUUID();
    void setupDocument() throws Exception {
        Path json=directory.resolve("extraction.json");
        Files.writeString(json,"{\"fields\":{\"layout\":{\"value\":{\"pages\":[{\"page\":1},{\"page\":2}]}}}}");
        Document doc=new Document(); doc.setJsonPath(json.toString());
        when(documents.findById(id)).thenReturn(Optional.of(doc));
    }
    @Test void savesOnlySelectedPage() throws Exception {
        setupDocument(); Category category=new Category(); category.setId(categoryId); category.setName("Invoice"); category.setActive(true);
        when(categories.findById(categoryId)).thenReturn(Optional.of(category));
        controller.update(id,2,new PageCategoryController.Input(categoryId));
        verify(jdbc).update(startsWith("INSERT INTO document_page_categories"),eq(id),eq(2),eq(categoryId),eq("Invoice"));
        verify(events).changed(id);
    }
    @Test void rejectsInactiveCategory() throws Exception {
        setupDocument(); when(categories.findById(categoryId)).thenReturn(Optional.of(new Category()));
        assertThrows(ResponseStatusException.class,()->controller.update(id,1,new PageCategoryController.Input(categoryId)));
        verifyNoInteractions(events);
    }
    @Test void rejectsMissingPage() throws Exception {
        setupDocument(); assertThrows(ResponseStatusException.class,()->controller.update(id,3,new PageCategoryController.Input(categoryId)));
        verifyNoInteractions(categories,events);
    }
    @Test void clearsOnlySelectedPage() throws Exception {
        setupDocument(); controller.update(id,2,new PageCategoryController.Input(null));
        verify(jdbc).update("DELETE FROM document_page_categories WHERE document_id=? AND page=?",id,2);
        verifyNoInteractions(categories);
    }
}
