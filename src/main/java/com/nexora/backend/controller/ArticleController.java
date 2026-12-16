package com.nexora.backend.controller;

import com.nexora.backend.entity.Article;
import com.nexora.backend.entity.ArticleStatus;
import com.nexora.backend.entity.Category;
import com.nexora.backend.repository.ArticleRepository;
import com.nexora.backend.repository.CategoryRepository;
import com.nexora.backend.security.ClientIpUtils;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/articles")
public class ArticleController {

    private static final int MAX_SEARCH_QUERY_LENGTH = 200;
    private static final long VIEW_COOLDOWN_MS = 5 * 60_000L;
    private static final int MAX_TRACKED_VIEWS = 10_000;

    @Autowired
    private ArticleRepository articleRepository;

    @Autowired
    private CategoryRepository categoryRepository;

    @Value("${chat.trust-proxy-headers:false}")
    private boolean trustProxyHeaders;

    private final Map<String, Long> recentViews = new LinkedHashMap<>(256, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Long> eldest) {
            return size() > MAX_TRACKED_VIEWS;
        }
    };

    private boolean isAuthenticatedAdmin() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.isAuthenticated() && !(auth instanceof AnonymousAuthenticationToken);
    }

    private boolean shouldIncrementView(HttpServletRequest request, String slug) {
        String ip = ClientIpUtils.resolve(request, trustProxyHeaders);
        String key = ip + "|" + slug;
        long now = System.currentTimeMillis();
        synchronized (recentViews) {
            Long lastViewed = recentViews.get(key);
            if (lastViewed != null && (now - lastViewed) < VIEW_COOLDOWN_MS) {
                return false;
            }
            recentViews.put(key, now);
            return true;
        }
    }

    private String escapeLikeWildcards(String input) {
        return input.replace("!", "!!")
                .replace("%", "!%")
                .replace("_", "!_");
    }

    // The frontend only sends {id} placeholders for categories, not full
    // Category objects, so we re-resolve them to the real managed entities
    // here rather than trusting the detached objects Jackson builds. This
    // is also what was causing every article to end up "Uncategorized":
    // the placeholders were never looked up before being saved.
    private List<Category> resolveCategories(List<Category> requested) {
        if (requested == null || requested.isEmpty()) {
            return new ArrayList<>();
        }
        List<Long> ids = requested.stream()
                .map(Category::getId)
                .collect(Collectors.toList());
        return categoryRepository.findAllById(ids);
    }

    @GetMapping("/search")
    public List<Article> searchArticles(@RequestParam String query) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        String trimmed = query.trim();
        if (trimmed.length() > MAX_SEARCH_QUERY_LENGTH) {
            trimmed = trimmed.substring(0, MAX_SEARCH_QUERY_LENGTH);
        }
        String escaped = escapeLikeWildcards(trimmed);
        if (isAuthenticatedAdmin()) {
            return articleRepository.searchAllByQueryEscaped(escaped);
        }
        return articleRepository.searchByStatusAndQuery(ArticleStatus.PUBLISHED, escaped);
    }

    // GET all articles (public callers receive only PUBLISHED articles; authenticated admins see drafts too)
    @GetMapping
    public List<Article> getAllArticles() {
        if (isAuthenticatedAdmin()) {
            return articleRepository.findAll();
        }
        return articleRepository.findByStatus(ArticleStatus.PUBLISHED);
    }

    // GET one article by slug (unpublished drafts are hidden from unauthenticated callers)
    @GetMapping("/{slug}")
    public ResponseEntity<Article> getArticleBySlug(@PathVariable String slug, HttpServletRequest httpRequest) {
        var found = isAuthenticatedAdmin()
                ? articleRepository.findBySlug(slug)
                : articleRepository.findBySlugAndStatus(slug, ArticleStatus.PUBLISHED);
        return found
                .map(article -> {
                    if (shouldIncrementView(httpRequest, slug)) {
                        long currentViews = article.getViews() != null ? article.getViews() : 0L;
                        article.setViews(currentViews + 1);
                        articleRepository.save(article);
                    }
                    return ResponseEntity.ok(article);
                })
                .orElse(ResponseEntity.notFound().build());
    }

    // POST create a new article
    @PostMapping
    public Article createArticle(@Valid @RequestBody Article article) {
        article.setId(null);
        article.setViews(0L);
        article.setCategories(resolveCategories(article.getCategories()));
        return articleRepository.save(article);
    }

    // PUT update an existing article
    @PutMapping("/{id}")
    public ResponseEntity<Article> updateArticle(@PathVariable Long id, @Valid @RequestBody Article updatedArticle) {
        return articleRepository.findById(id)
                .map(article -> {
                    article.setTitle(updatedArticle.getTitle());
                    article.setSlug(updatedArticle.getSlug());
                    article.setExcerpt(updatedArticle.getExcerpt());
                    article.setContent(updatedArticle.getContent());
                    article.setAuthor(updatedArticle.getAuthor());
                    article.setDate(updatedArticle.getDate());
                    article.setReadTime(updatedArticle.getReadTime());
                    article.setFeatured(updatedArticle.isFeatured());
                    article.setStatus(updatedArticle.getStatus());
                    article.setImagePath(updatedArticle.getImagePath());
                    article.setMetaTitle(updatedArticle.getMetaTitle());
                    article.setMetaDescription(updatedArticle.getMetaDescription());
                    article.setCategories(resolveCategories(updatedArticle.getCategories()));
                    return ResponseEntity.ok(articleRepository.save(article));
                })
                .orElse(ResponseEntity.notFound().build());
    }

    // DELETE an article
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> deleteArticle(@PathVariable Long id) {
        if (!articleRepository.existsById(id)) {
            return ResponseEntity.notFound().build();
        }
        articleRepository.deleteById(id);
        return ResponseEntity.noContent().build();
    }
}
