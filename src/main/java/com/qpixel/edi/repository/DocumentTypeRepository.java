package com.qpixel.edi.repository;
import com.qpixel.edi.entity.DocumentTypeDefinition;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
public interface DocumentTypeRepository extends JpaRepository<DocumentTypeDefinition, UUID> {
    boolean existsByNameIgnoreCaseAndIdNot(String name, UUID id);
    java.util.List<DocumentTypeDefinition> findByIsActiveTrueOrderByNameAsc();
}
