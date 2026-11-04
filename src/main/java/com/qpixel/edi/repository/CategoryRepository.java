package com.qpixel.edi.repository;
import com.qpixel.edi.entity.Category;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
public interface CategoryRepository extends JpaRepository<Category, UUID> {
    java.util.List<Category> findByIsActiveTrueOrderByNameAsc();
}
