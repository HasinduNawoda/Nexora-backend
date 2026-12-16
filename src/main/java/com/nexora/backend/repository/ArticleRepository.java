package com.nexora.backend.repository;

import com.nexora.backend.entity.Article;
import com.nexora.backend.entity.ArticleStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface ArticleRepository extends JpaRepository<Article, Long> {
    Optional<Article> findBySlug(String slug);

    Optional<Article> findBySlugAndStatus(String slug, ArticleStatus status);

    List<Article> findByStatus(ArticleStatus status);

    List<Article> findByTitleContainingIgnoreCaseOrContentContainingIgnoreCase(String title, String content);

    @Query("SELECT a FROM Article a WHERE a.status = :status " +
            "AND (LOWER(a.title) LIKE LOWER(CONCAT('%', :query, '%')) ESCAPE '!' " +
            "OR LOWER(a.content) LIKE LOWER(CONCAT('%', :query, '%')) ESCAPE '!')")
    List<Article> searchByStatusAndQuery(@Param("status") ArticleStatus status, @Param("query") String query);

    @Query("SELECT a FROM Article a WHERE " +
            "LOWER(a.title) LIKE LOWER(CONCAT('%', :query, '%')) ESCAPE '!' " +
            "OR LOWER(a.content) LIKE LOWER(CONCAT('%', :query, '%')) ESCAPE '!'")
    List<Article> searchAllByQueryEscaped(@Param("query") String query);

    List<Article> findByCategoriesId(Long categoryId);

    List<Article> findTop5ByStatusOrderByDateDescIdDesc(ArticleStatus status);

    /**
     * Indexed PostgreSQL full-text search using the article.search_vector tsvector column + GIN index.
     */
    @Query(value = "SELECT * FROM article a " +
            "WHERE a.status = :status " +
            "AND a.id <> :excludeId " +
            "AND a.search_vector @@ to_tsquery('english', :tsQuery) " +
            "ORDER BY ts_rank(a.search_vector, to_tsquery('english', :tsQuery)) DESC, a.date DESC, a.id DESC " +
            "LIMIT :limit",
            nativeQuery = true)
    List<Article> searchPublishedByKeywords(@Param("status") String status,
                                            @Param("excludeId") long excludeId,
                                            @Param("tsQuery") String tsQuery,
                                            @Param("limit") int limit);
}
