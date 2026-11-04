package com.qpixel.edi.workspace;

import com.qpixel.edi.entity.DocumentTypeDefinition;
import com.qpixel.edi.repository.DocumentTypeRepository;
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

@RestController @RequestMapping("/api/v1/document-types")
public class DocumentTypeController {
    public record Input(@NotBlank @Size(max=100) String name, @NotNull @Size(max=2000) String description, @NotNull Boolean isActive) {}
    public record View(UUID id,String name,String description,boolean isActive,OffsetDateTime createdAt,OffsetDateTime updatedAt) {}
    private final DocumentTypeRepository types;
    private final AuditService audit;
    public DocumentTypeController(DocumentTypeRepository types,AuditService audit) { this.types=types; this.audit=audit; }
    private View view(DocumentTypeDefinition c) { return new View(c.getId(),c.getName(),c.getDescription(),c.isActive(),c.getCreatedAt(),c.getUpdatedAt()); }
    private DocumentTypeDefinition find(UUID id) { return types.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,"Document type not found")); }
    @GetMapping public List<View> list(@RequestParam(defaultValue="0") @Min(0) int page) {
        return types.findAll(PageRequest.of(page,50,Sort.by("name").ascending().and(Sort.by("id")))).stream().map(this::view).toList();
    }
    @GetMapping("/active") public List<View> active() {
        return types.findByIsActiveTrueOrderByNameAsc().stream().map(this::view).toList();
    }
    @GetMapping("/{id}") public View get(@PathVariable UUID id) { return view(find(id)); }
    @PostMapping @ResponseStatus(HttpStatus.CREATED) @Transactional
    public View create(@Valid @RequestBody Input input) { return save(new DocumentTypeDefinition(),input,"DOCUMENT_TYPE_CREATED"); }
    @PutMapping("/{id}") @Transactional
    public View update(@PathVariable UUID id,@Valid @RequestBody Input input) { return save(find(id),input,"DOCUMENT_TYPE_UPDATED"); }
    private View save(DocumentTypeDefinition type,Input input,String action) {
        String name=input.name().strip();
        if(name.isBlank()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Document type name is required");
        if(types.existsByNameIgnoreCaseAndIdNot(name,type.getId()==null ? new UUID(0,0) : type.getId()))
            throw new ResponseStatusException(HttpStatus.CONFLICT,"A document type with this name already exists");
        type.setName(name); type.setDescription(input.description().strip()); type.setActive(input.isActive());
        try { types.saveAndFlush(type); }
        catch (DataIntegrityViolationException e) { throw new ResponseStatusException(HttpStatus.CONFLICT,"A document type with this name already exists"); }
        audit.record(action,type.getId(),Map.of("name",type.getName(),"isActive",type.isActive())); return view(type);
    }
    @DeleteMapping("/{id}") @ResponseStatus(HttpStatus.NO_CONTENT) @Transactional
    public void delete(@PathVariable UUID id) { var type=find(id); types.delete(type); types.flush(); audit.record("DOCUMENT_TYPE_DELETED",id,Map.of("name",type.getName())); }
}
