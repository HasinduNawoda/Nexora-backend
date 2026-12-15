package com.nexora.backend.repository;

import com.nexora.backend.entity.Article;
import com.nexora.backend.entity.ArticleStatus;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface ArticleRepository extends JpaRepository<Article, Long> {
    Optional<Article> findBySlug(String slug);

    Optional<Article> findBySlugAndStatus(String slug, ArticleStatus status);

    List<Article> findByTitleContainingIgnoreCaseOrContentContainingIgnoreCase(String title, String content);

    List<Article> findByCategoriesId(Long categoryId);

    List<Article> findTop5ByStatusOrderByDateDescIdDesc(ArticleStatus status);

    @Query("SELECT a FROM Article a WHERE a.status = :status " +
            "AND (:excludeId IS NULL OR a.id <> :excludeId) " +
            "AND (" +
            "  (:kw1 IS NOT NULL AND (LOWER(a.title) LIKE LOWER(CONCAT('%', :kw1, '%')) " +
            "    OR LOWER(COALESCE(a.excerpt, '')) LIKE LOWER(CONCAT('%', :kw1, '%')) " +
            "    OR LOWER(a.content) LIKE LOWER(CONCAT('%', :kw1, '%')))) " +
            "  OR (:kw2 IS NOT NULL AND (LOWER(a.title) LIKE LOWER(CONCAT('%', :kw2, '%')) " +
            "    OR LOWER(COALESCE(a.excerpt, '')) LIKE LOWER(CONCAT('%', :kw2, '%')) " +
            "    OR LOWER(a.content) LIKE LOWER(CONCAT('%', :kw2, '%')))) " +
            "  OR (:kw3 IS NOT NULL AND (LOWER(a.title) LIKE LOWER(CONCAT('%', :kw3, '%')) " +
            "    OR LOWER(COALESCE(a.excerpt, '')) LIKE LOWER(CONCAT('%', :kw3, '%')) " +
            "    OR LOWER(a.content) LIKE LOWER(CONCAT('%', :kw3, '%'))))" +
            ") ORDER BY a.date DESC, a.id DESC")
    List<Article> searchPublishedByKeywords(@Param("status") ArticleStatus status,
                                            @Param("excludeId") Long excludeId,
                                            @Param("kw1") String kw1,
                                            @Param("kw2") String kw2,
                                            @Param("kw3") String kw3,
                                            Pageable pageable);
}
