package com.nexora.backend.service;

import com.nexora.backend.dto.NewsItemResponse;
import com.nexora.backend.dto.NewsPageResponse;
import com.nexora.backend.dto.ReadStatusResponse;
import com.nexora.backend.entity.NewsItem;
import com.nexora.backend.repository.NewsItemRepository;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Collectors;

@Service
public class NewsService {

    private static final int MAX_PAGE_SIZE = 100;
    private static final int MAX_FILTER_LENGTH = 200;

    private final NewsItemRepository newsItemRepository;

    public NewsService(NewsItemRepository newsItemRepository) {
        this.newsItemRepository = newsItemRepository;
    }

    public NewsPageResponse getNewsItems(String query, String source, String category,
                                         Boolean read, int page, int size) {
        int safePage = Math.max(0, page);
        int safeSize = Math.min(Math.max(1, size), MAX_PAGE_SIZE);

        Specification<NewsItem> spec = buildSpecification(query, source, category, read);
        PageRequest pageRequest = PageRequest.of(safePage, safeSize, Sort.by(Sort.Direction.DESC, "receivedAt"));

        Page<NewsItem> resultPage = newsItemRepository.findAll(spec, pageRequest);

        List<NewsItemResponse> items = resultPage.getContent().stream()
                .map(this::toResponse)
                .collect(Collectors.toList());

        return new NewsPageResponse(items, resultPage.getNumber(), resultPage.getTotalPages());
    }

    public NewsItemResponse getNewsItem(Long id) {
        Optional<NewsItem> opt = newsItemRepository.findById(id);
        if (opt.isEmpty()) {
            return null;
        }

        NewsItem item = opt.get();
        if (!item.isRead()) {
            item.setRead(true);
            newsItemRepository.save(item);
        }

        return toResponse(item);
    }

    public ReadStatusResponse updateReadStatus(Long id, boolean read) {
        Optional<NewsItem> opt = newsItemRepository.findById(id);
        if (opt.isEmpty()) {
            return null;
        }

        NewsItem item = opt.get();
        item.setRead(read);
        newsItemRepository.save(item);

        return new ReadStatusResponse(item.isRead());
    }

    public boolean dismissNewsItem(Long id) {
        if (!newsItemRepository.existsById(id)) {
            return false;
        }
        newsItemRepository.deleteById(id);
        return true;
    }

    // ─── Private Helpers ─────────────────────────────────────────────────

    private Specification<NewsItem> buildSpecification(String query, String source,
                                                       String category, Boolean read) {
        return (root, criteriaQuery, cb) -> {
            List<Predicate> predicates = new ArrayList<>();

            String safeQuery = truncate(query);
            if (safeQuery != null) {
                String pattern = "%" + escapeLike(safeQuery.toLowerCase(Locale.ROOT)) + "%";
                predicates.add(cb.or(
                        cb.like(cb.lower(root.get("title")), pattern, '!'),
                        cb.like(cb.lower(root.get("preview")), pattern, '!'),
                        cb.like(cb.lower(root.get("source")), pattern, '!')
                ));
            }

            String safeSource = truncate(source);
            if (safeSource != null) {
                predicates.add(cb.equal(cb.lower(root.get("source")), safeSource.toLowerCase(Locale.ROOT)));
            }

            String safeCategory = truncate(category);
            if (safeCategory != null) {
                predicates.add(cb.equal(cb.lower(root.get("category")), safeCategory.toLowerCase(Locale.ROOT)));
            }

            if (read != null) {
                predicates.add(cb.equal(root.get("read"), read));
            }

            return cb.and(predicates.toArray(new Predicate[0]));
        };
    }

    private String truncate(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.length() > MAX_FILTER_LENGTH ? trimmed.substring(0, MAX_FILTER_LENGTH) : trimmed;
    }

    private String escapeLike(String input) {
        return input.replace("!", "!!")
                .replace("%", "!%")
                .replace("_", "!_");
    }

    private NewsItemResponse toResponse(NewsItem item) {
        return new NewsItemResponse(
                item.getId(),
                item.getTitle(),
                item.getSource(),
                item.getReceivedAt() != null ? item.getReceivedAt().toString() : null,
                item.getCategory(),
                item.getPreview(),
                item.getSourceUrl(),
                item.isRead()
        );
    }
}
