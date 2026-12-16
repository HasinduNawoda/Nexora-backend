package com.nexora.backend.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexora.backend.dto.ChatHistoryItem;
import com.nexora.backend.dto.ChatRequest;
import com.nexora.backend.dto.ChatResponse;
import com.nexora.backend.entity.ArticleStatus;
import com.nexora.backend.repository.ArticleRepository;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WebSearchAndChatFallbackTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void webSearchServiceParsesNewsRssAndWikipediaSafelyAndCachesResults() throws Exception {
        AtomicInteger newsHits = new AtomicInteger();
        AtomicInteger wikiHits = new AtomicInteger();

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/rss", exchange -> {
            newsHits.incrementAndGet();
            String xml = """
                    <rss><channel>
                      <item>
                        <title>xAI Releases Grok Update</title>
                        <link>https://news.example.com/xai-grok</link>
                        <pubDate>Wed, 16 Dec 2026 09:00:00 GMT</pubDate>
                        <source>TechNews</source>
                        <description>&lt;b&gt;New release&lt;/b&gt; from Elon Musk's team.</description>
                      </item>
                      <item>
                        <title>Bad Link</title>
                        <link>javascript:alert(1)</link>
                      </item>
                    </channel></rss>
                    """;
            byte[] bytes = xml.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        server.createContext("/wiki", exchange -> {
            wikiHits.incrementAndGet();
            String json = """
                    {"query":{"search":[{"title":"Elon Musk","snippet":"Business <span class=\\"searchmatch\\">magnate</span> and founder."}]}}
                    """;
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        server.start();

        try {
            int port = server.getAddress().getPort();
            WebSearchService service = new WebSearchService(
                    objectMapper,
                    HttpClient.newHttpClient(),
                    Clock.fixed(Instant.parse("2026-12-16T10:00:00Z"), ZoneOffset.UTC),
                    "http://127.0.0.1:" + port + "/rss?q=%s",
                    "http://127.0.0.1:" + port + "/wiki?q=%s"
            );

            List<WebSearchService.WebSearchResult> first = service.search("elon musk latest product");
            assertEquals(2, first.size());
            assertEquals("xAI Releases Grok Update", first.get(0).title());
            assertEquals("https://news.example.com/xai-grok", first.get(0).url());
            assertTrue(first.get(0).snippet().contains("New release"));
            assertEquals("Wikipedia: Elon Musk", first.get(1).title());
            assertEquals("https://en.wikipedia.org/wiki/Elon_Musk", first.get(1).url());

            // Second identical query uses in-memory TTL cache
            List<WebSearchService.WebSearchResult> second = service.search("elon musk latest product");
            assertEquals(2, second.size());
            assertEquals(1, newsHits.get());
            assertEquals(1, wikiHits.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void fallbackUsesHistoryFollowUpQueryInjectsWebResultsSkipsThoughtsAndUses4096Tokens() throws Exception {
        ArticleRepository articleRepo = mock(ArticleRepository.class);
        when(articleRepo.findTop5ByStatusOrderByDateDescIdDesc(ArticleStatus.PUBLISHED)).thenReturn(List.of());

        WebSearchService mockWebSearch = mock(WebSearchService.class);
        when(mockWebSearch.search(anyString())).thenReturn(List.of(
                new WebSearchService.WebSearchResult(
                        "xAI Announces Latest Product",
                        "https://example.com/xai-product",
                        "TechDaily · Dec 2026 — Latest update from Elon Musk's companies."
                )
        ));

        AtomicInteger geminiAttempt = new AtomicInteger();
        AtomicReference<String> fallbackBodyRef = new AtomicReference<>("");

        HttpServer geminiServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        geminiServer.createContext("/", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            int attempt = geminiAttempt.incrementAndGet();
            if (attempt == 1) {
                byte[] err = "{\"error\":{\"code\":429}}".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(429, err.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(err);
                }
                return;
            }
            fallbackBodyRef.set(body);
            String okJson = """
                    {
                      "candidates": [{
                        "content": {
                          "parts": [
                            {"text": "internal chain of thought", "thought": true},
                            {"text": "Based on external web sources, xAI announced its latest product update.\\n[[NEXORA_SOURCES: NONE]]\\n[[WEB_SOURCES: 1]]"}
                          ]
                        }
                      }]
                    }
                    """;
            byte[] okBytes = okJson.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, okBytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(okBytes);
            }
        });
        geminiServer.start();

        try {
            String baseUrl = "http://127.0.0.1:" + geminiServer.getAddress().getPort() + "/";
            ChatService chatService = new ChatService(
                    articleRepo,
                    objectMapper,
                    "test-api-key",
                    "gemini-3.5-flash-lite",
                    baseUrl,
                    HttpClient.newHttpClient(),
                    Clock.fixed(Instant.parse("2026-12-16T10:00:00Z"), ZoneOffset.UTC),
                    mockWebSearch
            );

            ChatRequest req = new ChatRequest();
            req.setMessage("then check and tell me");
            ChatHistoryItem prevUser = new ChatHistoryItem();
            prevUser.setRole("user");
            prevUser.setText("what is elon musk's latest product");
            req.setHistory(List.of(prevUser));

            ChatResponse response = chatService.chat(req);

            verify(mockWebSearch).search(argThat(q -> q.contains("elon musk") && q.contains("latest product")));

            String fallbackReq = fallbackBodyRef.get();
            JsonNode reqJson = objectMapper.readTree(fallbackReq);
            assertEquals(4096, reqJson.path("generationConfig").path("maxOutputTokens").asInt());
            String systemText = reqJson.path("systemInstruction").path("parts").get(0).path("text").asText();
            assertFalse(systemText.contains("use the Google Search tool"));
            assertTrue(systemText.contains("<web_search_results>"));
            assertTrue(systemText.contains("https://example.com/xai-product"));

            assertFalse(response.getReply().contains("internal chain of thought"));
            assertFalse(response.getReply().contains("WEB_SOURCES"));
            assertTrue(response.getReply().contains("xAI announced its latest product update"));
            assertEquals(1, response.getSources().size());
            assertEquals("WEB", response.getSources().get(0).getType());
            assertEquals("https://example.com/xai-product", response.getSources().get(0).getUrl());
        } finally {
            geminiServer.stop(0);
        }
    }
}
