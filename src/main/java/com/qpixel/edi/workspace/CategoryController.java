package com.qpixel.edi.workspace;

import com.qpixel.edi.entity.Category;
import com.qpixel.edi.repository.CategoryRepository;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.*;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController @RequestMapping("/api/v1/categories")
public class CategoryController {
    public record Input(@NotBlank @Size(max=150) String name, @NotNull @Size(max=2000) String description, @NotNull Boolean isActive) {}
    public record View(UUID id,String name,String description,boolean isActive,OffsetDateTime createdAt,OffsetDateTime updatedAt) {}
    private final CategoryRepository categories;
    private final AuditService audit;
    public CategoryController(CategoryRepository categories,AuditService audit) { this.categories=categories; this.audit=audit; }
    private View view(Category c) { return new View(c.getId(),c.getName(),c.getDescription(),c.isActive(),c.getCreatedAt(),c.getUpdatedAt()); }
    private Category find(UUID id) { return categories.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,"Category not found")); }
    @GetMapping public List<View> list(@RequestParam(defaultValue="0") @Min(0) int page) {
        return categories.findAll(PageRequest.of(page,50,Sort.by("name").ascending().and(Sort.by("id")))).stream().map(this::view).toList();
    }
    @GetMapping("/active") public List<View> active() {
        return categories.findByIsActiveTrueOrderByNameAsc().stream().map(this::view).toList();
    }
    @GetMapping("/{id}") public View get(@PathVariable UUID id) { return view(find(id)); }
    @PostMapping @ResponseStatus(HttpStatus.CREATED) @Transactional
    public View create(@Valid @RequestBody Input input) { return save(new Category(),input,"CATEGORY_CREATED"); }
    @PutMapping("/{id}") @Transactional
    public View update(@PathVariable UUID id,@Valid @RequestBody Input input) { return save(find(id),input,"CATEGORY_UPDATED"); }
    private View save(Category category,Input input,String action) {
        category.setName(input.name().strip()); category.setDescription(input.description().strip()); category.setActive(input.isActive());
        try { categories.saveAndFlush(category); }
        catch (DataIntegrityViolationException e) { throw new ResponseStatusException(HttpStatus.CONFLICT,"A category with this name already exists"); }
        audit.record(action,category.getId(),Map.of("name",category.getName(),"isActive",category.isActive())); return view(category);
    }
    @DeleteMapping("/{id}") @ResponseStatus(HttpStatus.NO_CONTENT) @Transactional
    public void delete(@PathVariable UUID id) { var category=find(id); categories.delete(category); categories.flush(); audit.record("CATEGORY_DELETED",id,Map.of("name",category.getName())); }
}
