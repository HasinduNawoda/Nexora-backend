package com.nexora.backend.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.parser.Parser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Lightweight, free live web-search fallback using official public feeds/APIs
 * (Google News RSS + Wikipedia Search API) when Gemini native google_search
 * grounding quota is unavailable. Uses bounded TTL caching and strict timeouts.
 */
@Service
public class WebSearchService {

    private static final Logger log = LoggerFactory.getLogger(WebSearchService.class);

    private static final String GOOGLE_NEWS_RSS_TEMPLATE =
            "https://news.google.com/rss/search?q=%s&hl=en-US&gl=US&ceid=US:en";
    private static final String WIKIPEDIA_API_TEMPLATE =
            "https://en.wikipedia.org/w/api.php?action=query&list=search&srsearch=%s&srlimit=3&format=json&utf8=1";
    private static final String USER_AGENT = "NexoraBot/1.0 (+https://nexora.hasindunawoda78.workers.dev)";

    private static final int MAX_RESULTS = 5;
    private static final int MAX_CACHED_QUERIES = 100;
    private static final long SEARCH_CACHE_TTL_MS = 60_000L;
    private static final int MAX_RESPONSE_CHARS = 262_144;

    public record WebSearchResult(String title, String url, String snippet) {
    }

    private record CachedSearch(List<WebSearchResult> results, long expiresAtMs) {
        boolean isExpired(long now) {
            return now > expiresAtMs;
        }
    }

    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final Clock clock;
    private final String googleNewsTemplate;
    private final String wikipediaTemplate;

    private final Map<String, CachedSearch> searchCache = Collections.synchronizedMap(
            new LinkedHashMap<>(MAX_CACHED_QUERIES, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, CachedSearch> eldest) {
                    return size() > MAX_CACHED_QUERIES;
                }
            }
    );

    @Autowired
    public WebSearchService(ObjectMapper objectMapper) {
        this(
                objectMapper,
                HttpClient.newBuilder()
                        .connectTimeout(Duration.ofSeconds(3))
                        .followRedirects(HttpClient.Redirect.NORMAL)
                        .build(),
                Clock.systemUTC(),
                GOOGLE_NEWS_RSS_TEMPLATE,
                WIKIPEDIA_API_TEMPLATE
        );
    }

    WebSearchService(
            ObjectMapper objectMapper,
            HttpClient httpClient,
            Clock clock,
            String googleNewsTemplate,
            String wikipediaTemplate) {
        this.objectMapper = objectMapper;
        this.httpClient = httpClient;
        this.clock = clock;
        this.googleNewsTemplate = googleNewsTemplate;
        this.wikipediaTemplate = wikipediaTemplate;
    }

    public List<WebSearchResult> search(String rawQuery) {
        if (rawQuery == null || rawQuery.isBlank()) {
            return List.of();
        }
        String query = rawQuery.replaceAll("\\s+", " ").trim();
        if (query.length() > 160) {
            query = query.substring(0, 160).trim();
        }
        String cacheKey = query.toLowerCase(Locale.ROOT);
        long now = clock.millis();

        CachedSearch cached = searchCache.get(cacheKey);
        if (cached != null && !cached.isExpired(now)) {
            return cached.results();
        }

        String encoded = URLEncoder.encode(query, StandardCharsets.UTF_8);

        CompletableFuture<List<WebSearchResult>> newsFuture =
                fetchAsync(String.format(googleNewsTemplate, encoded))
                        .thenApply(this::parseGoogleNewsRss)
                        .orTimeout(4, TimeUnit.SECONDS)
                        .exceptionally(ex -> {
                            log.debug("Google News RSS fallback unavailable: {}", ex.getMessage());
                            return List.of();
                        });

        CompletableFuture<List<WebSearchResult>> wikiFuture =
                fetchAsync(String.format(wikipediaTemplate, encoded))
                        .thenApply(this::parseWikipediaJson)
                        .orTimeout(4, TimeUnit.SECONDS)
                        .exceptionally(ex -> {
                            log.debug("Wikipedia search fallback unavailable: {}", ex.getMessage());
                            return List.of();
                        });

        List<WebSearchResult> merged = mergeResults(newsFuture.join(), wikiFuture.join());
        if (!merged.isEmpty()) {
            searchCache.put(cacheKey, new CachedSearch(merged, now + SEARCH_CACHE_TTL_MS));
        }
        return merged;
    }

    private CompletableFuture<String> fetchAsync(String url) {
        if (url == null || url.isBlank()) {
            return CompletableFuture.completedFuture("");
        }
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(3))
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json, application/rss+xml, application/xml, text/xml")
                .GET()
                .build();

        return httpClient.sendAsync(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
                .thenApply(res -> {
                    if (res.statusCode() < 200 || res.statusCode() >= 300 || res.body() == null) {
                        return "";
                    }
                    String body = res.body();
                    return body.length() > MAX_RESPONSE_CHARS ? body.substring(0, MAX_RESPONSE_CHARS) : body;
                });
    }

    List<WebSearchResult> parseGoogleNewsRss(String xml) {
        if (xml == null || xml.isBlank()) {
            return List.of();
        }
        List<WebSearchResult> results = new ArrayList<>();
        try {
            Document doc = Jsoup.parse(xml, "", Parser.xmlParser());
            for (Element item : doc.select("item")) {
                if (results.size() >= 3) {
                    break;
                }
                String title = cleanText(item.selectFirst("title") != null ? item.selectFirst("title").text() : "", 140);
                String link = item.selectFirst("link") != null ? item.selectFirst("link").text().trim() : "";
                String pubDate = cleanText(item.selectFirst("pubDate") != null ? item.selectFirst("pubDate").text() : "", 40);
                String source = cleanText(item.selectFirst("source") != null ? item.selectFirst("source").text() : "", 60);
                String rawDesc = item.selectFirst("description") != null ? item.selectFirst("description").text() : "";
                String desc = cleanText(Jsoup.parse(rawDesc).text(), 240);

                if (title.isEmpty() || !isSafeHttpUrl(link)) {
                    continue;
                }

                StringBuilder snippet = new StringBuilder();
                if (!source.isEmpty()) {
                    snippet.append(source);
                }
                if (!pubDate.isEmpty()) {
                    if (!snippet.isEmpty()) snippet.append(" · ");
                    snippet.append(pubDate);
                }
                if (!desc.isEmpty() && !desc.equalsIgnoreCase(title)) {
                    if (!snippet.isEmpty()) snippet.append(" — ");
                    snippet.append(desc);
                }
                results.add(new WebSearchResult(title, link, snippet.toString()));
            }
        } catch (Exception e) {
            log.debug("Failed to parse Google News RSS: {}", e.getMessage());
        }
        return results;
    }

    List<WebSearchResult> parseWikipediaJson(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        List<WebSearchResult> results = new ArrayList<>();
        try {
            JsonNode root = objectMapper.readTree(json);
            JsonNode items = root.path("query").path("search");
            if (!items.isArray()) {
                return List.of();
            }
            for (JsonNode item : items) {
                if (results.size() >= 2) {
                    break;
                }
                String title = cleanText(item.path("title").asText(""), 140);
                String rawSnippet = item.path("snippet").asText("");
                String snippet = cleanText(Jsoup.parse(rawSnippet).text(), 320);
                if (title.isEmpty()) {
                    continue;
                }
                String slug = URLEncoder.encode(title.replace(' ', '_'), StandardCharsets.UTF_8)
                        .replace("+", "%20");
                String url = "https://en.wikipedia.org/wiki/" + slug;
                results.add(new WebSearchResult("Wikipedia: " + title, url, snippet));
            }
        } catch (Exception e) {
            log.debug("Failed to parse Wikipedia response: {}", e.getMessage());
        }
        return results;
    }

    private List<WebSearchResult> mergeResults(List<WebSearchResult> news, List<WebSearchResult> wiki) {
        List<WebSearchResult> combined = new ArrayList<>(MAX_RESULTS);
        Set<String> seenUrls = new LinkedHashSet<>();
        for (WebSearchResult r : news) {
            if (combined.size() >= MAX_RESULTS) break;
            if (seenUrls.add(r.url())) combined.add(r);
        }
        for (WebSearchResult r : wiki) {
            if (combined.size() >= MAX_RESULTS) break;
            if (seenUrls.add(r.url())) combined.add(r);
        }
        return List.copyOf(combined);
    }

    private boolean isSafeHttpUrl(String rawUrl) {
        try {
            URI uri = URI.create(rawUrl.trim());
            String scheme = uri.getScheme();
            return scheme != null
                    && (scheme.equalsIgnoreCase("https") || scheme.equalsIgnoreCase("http"))
                    && uri.getHost() != null
                    && !uri.getHost().isBlank();
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private String cleanText(String raw, int maxLen) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String normalized = raw.replaceAll("\\s+", " ").trim();
        return normalized.length() > maxLen ? normalized.substring(0, maxLen) + "..." : normalized;
    }
}
