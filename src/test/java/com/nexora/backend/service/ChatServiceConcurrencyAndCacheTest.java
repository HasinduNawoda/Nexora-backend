package com.nexora.backend.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexora.backend.dto.ChatRequest;
import com.nexora.backend.dto.ChatResponse;
import com.nexora.backend.entity.Article;
import com.nexora.backend.entity.ArticleStatus;
import com.nexora.backend.exception.ChatServiceException;
import com.nexora.backend.repository.ArticleRepository;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Flow;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ChatServiceConcurrencyAndCacheTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    private static final class MutableClock extends Clock {
        private final AtomicLong millis;

        MutableClock(long initialMillis) {
            this.millis = new AtomicLong(initialMillis);
        }

        void advanceMillis(long delta) {
            millis.addAndGet(delta);
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.of("UTC");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(millis.get());
        }

        @Override
        public long millis() {
            return millis.get();
        }
    }

    @SuppressWarnings("unchecked")
    private HttpResponse<String> mockHttpResponse(int status, String body) {
        HttpResponse<String> resp = mock(HttpResponse.class);
        when(resp.statusCode()).thenReturn(status);
        when(resp.body()).thenReturn(body);
        return resp;
    }

    private String readRequestBody(HttpRequest req) {
        HttpRequest.BodyPublisher publisher = req.bodyPublisher().orElseThrow();
        List<ByteBuffer> buffers = new ArrayList<>();
        CountDownLatch latch = new CountDownLatch(1);
        publisher.subscribe(new Flow.Subscriber<>() {
            @Override
            public void onSubscribe(Flow.Subscription subscription) {
                subscription.request(Long.MAX_VALUE);
            }

            @Override
            public void onNext(ByteBuffer item) {
                buffers.add(item);
            }

            @Override
            public void onError(Throwable throwable) {
                latch.countDown();
            }

            @Override
            public void onComplete() {
                latch.countDown();
            }
        });
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        StringBuilder sb = new StringBuilder();
        for (ByteBuffer buf : buffers) {
            sb.append(StandardCharsets.UTF_8.decode(buf));
        }
        return sb.toString();
    }

    private ArticleRepository baseRepo() {
        ArticleRepository repo = mock(ArticleRepository.class);
        when(repo.findTop5ByStatusOrderByDateDescIdDesc(ArticleStatus.PUBLISHED)).thenReturn(List.of());
        when(repo.searchPublishedByKeywords(
                eq("PUBLISHED"), anyLong(), anyString(), anyInt()))
                .thenReturn(List.of());
        return repo;
    }

    @Test
    void semaphorePermitsAreAlwaysReleasedWhenHttpClientThrowsOrTimesOut() throws Exception {
        ArticleRepository repo = baseRepo();
        HttpClient httpClient = mock(HttpClient.class);
        MutableClock clock = new MutableClock(1_000_000L);

        ChatService service = new ChatService(
                repo, objectMapper, "test-key", "gemini-3.5-flash-lite",
                "https://example.invalid/models/", httpClient, clock);

        assertEquals(30, service.availableGeminiPermits());

        // 1. Timeout exception
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenThrow(new HttpTimeoutException("Gemini read timed out"));
        ChatRequest req = new ChatRequest();
        req.setMessage("Timeout test");
        ChatServiceException timeoutEx = assertThrows(ChatServiceException.class, () -> service.chat(req));
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, timeoutEx.getStatus());
        assertEquals(30, service.availableGeminiPermits());

        // 2. Network IOException
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenThrow(new IOException("Connection reset"));
        assertThrows(ChatServiceException.class, () -> service.chat(req));
        assertEquals(30, service.availableGeminiPermits());

        // 3. Unchecked RuntimeException
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenThrow(new IllegalStateException("Unexpected HTTP client failure"));
        assertThrows(IllegalStateException.class, () -> service.chat(req));
        assertEquals(30, service.availableGeminiPermits());

        // 4. InterruptedException (must release permit and preserve interrupt flag)
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenThrow(new InterruptedException("Interrupted"));
        ChatServiceException interruptedEx = assertThrows(ChatServiceException.class, () -> service.chat(req));
        assertEquals(HttpStatus.GATEWAY_TIMEOUT, interruptedEx.getStatus());
        assertTrue(Thread.interrupted(), "Interrupt status should be preserved and cleared for remainder of test");
        assertEquals(30, service.availableGeminiPermits());

        // 5. Concurrent failures across 24 threads must never leak a single permit
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenThrow(new HttpTimeoutException("Simulated concurrent timeout"));
        ExecutorService pool = Executors.newFixedThreadPool(12);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < 24; i++) {
                futures.add(pool.submit(() -> {
                    ChatRequest r = new ChatRequest();
                    r.setMessage("Concurrent fail");
                    assertThrows(ChatServiceException.class, () -> service.chat(r));
                }));
            }
            for (Future<?> f : futures) {
                f.get();
            }
        } finally {
            pool.shutdownNow();
        }

        assertEquals(30, service.availableGeminiPermits(),
                "All 30 Semaphore permits must be restored after concurrent exceptions/timeouts");
    }

    @Test
    void searchGrounding429FallsBackToPlainGeminiDuringCooldownAndReEnablesAfterFiveMinutes() throws Exception {
        ArticleRepository repo = baseRepo();
        HttpClient httpClient = mock(HttpClient.class);
        MutableClock clock = new MutableClock(10_000_000L);

        ChatService service = new ChatService(
                repo, objectMapper, "test-key", "gemini-3.5-flash-lite",
                "https://example.invalid/models/", httpClient, clock);

        AtomicInteger totalCalls = new AtomicInteger(0);
        List<Boolean> searchToolIncludedPerCall = new ArrayList<>();

        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenAnswer(inv -> {
                    HttpRequest httpReq = inv.getArgument(0);
                    JsonNode body = objectMapper.readTree(readRequestBody(httpReq));
                    boolean hasSearchTool = body.has("tools");
                    synchronized (searchToolIncludedPerCall) {
                        searchToolIncludedPerCall.add(hasSearchTool);
                    }
                    int callNum = totalCalls.incrementAndGet();

                    if (callNum == 1) {
                        // First attempt with google_search returns 429 RESOURCE_EXHAUSTED
                        assertTrue(hasSearchTool);
                        return mockHttpResponse(429, "{\"error\":{\"code\":429,\"status\":\"RESOURCE_EXHAUSTED\"}}");
                    }
                    if (callNum == 2) {
                        // Immediate fallback without google_search succeeds
                        assertFalse(hasSearchTool);
                        return mockHttpResponse(200, """
                                {"candidates":[{"content":{"parts":[{"text":"Fallback answer\\n[[NEXORA_SOURCES: NONE]]"}]}}]}
                                """);
                    }
                    if (callNum == 3) {
                        // During 5-min cooldown, must skip google_search completely
                        assertFalse(hasSearchTool);
                        return mockHttpResponse(200, """
                                {"candidates":[{"content":{"parts":[{"text":"Cooldown answer\\n[[NEXORA_SOURCES: NONE]]"}]}}]}
                                """);
                    }
                    // After 5-min cooldown expires, google_search must be re-enabled automatically
                    assertTrue(hasSearchTool);
                    return mockHttpResponse(200, """
                            {
                              "candidates":[{
                                "content":{"parts":[{"text":"Grounded answer\\n[[NEXORA_SOURCES: NONE]]"}]},
                                "groundingMetadata":{"groundingChunks":[{"web":{"uri":"https://example.com/live","title":"Live Web"}}]}
                              }]
                            }
                            """);
                });

        // Request 1 at T0: hits 429 with google_search -> retries without google_search -> succeeds
        ChatRequest r1 = new ChatRequest();
        r1.setMessage("First question");
        ChatResponse res1 = service.chat(r1);
        assertEquals("Fallback answer", res1.getReply());

        // Request 2 at T0 + 2 minutes: inside cooldown -> only 1 HTTP call (no google_search)
        clock.advanceMillis(2 * 60_000L);
        ChatRequest r2 = new ChatRequest();
        r2.setMessage("Second question");
        ChatResponse res2 = service.chat(r2);
        assertEquals("Cooldown answer", res2.getReply());
        assertEquals(3, totalCalls.get(), "Cooldown request must not probe google_search");

        // Request 3 at T0 + 5 minutes + 1 ms: cooldown expired -> probes google_search again and succeeds
        clock.advanceMillis(3 * 60_000L + 1L);
        ChatRequest r3 = new ChatRequest();
        r3.setMessage("Third question");
        ChatResponse res3 = service.chat(r3);
        assertEquals("Grounded answer", res3.getReply());
        assertEquals(1, res3.getSources().size());
        assertEquals("WEB", res3.getSources().get(0).getType());
        assertEquals("https://example.com/live", res3.getSources().get(0).getUrl());

        assertEquals(List.of(true, false, false, true), searchToolIncludedPerCall);
    }

    @Test
    void articleCacheRespectsStrictMaxSizeBoundUnderRapidConcurrentDistinctIdsAndExpiresAfterTtl() throws Exception {
        ArticleRepository repo = baseRepo();
        HttpClient httpClient = mock(HttpClient.class);
        MutableClock clock = new MutableClock(50_000_000L);

        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenAnswer(inv -> mockHttpResponse(200, """
                        {"candidates":[{"content":{"parts":[{"text":"OK\\n[[NEXORA_SOURCES: NONE]]"}]}}]}
                        """));

        when(repo.findById(anyLong())).thenAnswer(inv -> {
            long id = inv.getArgument(0);
            Article a = new Article();
            a.setId(id);
            a.setSlug("article-" + id);
            a.setTitle("Article " + id);
            a.setContent("Body " + id);
            a.setDate(LocalDate.of(2026, 12, 15));
            a.setStatus(ArticleStatus.PUBLISHED);
            return Optional.of(a);
        });

        when(repo.findBySlugAndStatus(anyString(), eq(ArticleStatus.PUBLISHED))).thenAnswer(inv -> {
            String slug = inv.getArgument(0);
            Article a = new Article();
            a.setId(999L);
            a.setSlug(slug);
            a.setTitle("Title " + slug);
            a.setContent("Body " + slug);
            a.setDate(LocalDate.of(2026, 12, 15));
            a.setStatus(ArticleStatus.PUBLISHED);
            return Optional.of(a);
        });

        ChatService service = new ChatService(
                repo, objectMapper, "test-key", "gemini-3.5-flash-lite",
                "https://example.invalid/models/", httpClient, clock);

        // Fire 240 rapid concurrent requests across distinct articleIds & slugs (cache cap is 100).
        ExecutorService pool = Executors.newFixedThreadPool(16);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (long i = 1; i <= 240; i++) {
                final long id = i;
                futures.add(pool.submit(() -> {
                    ChatRequest req = new ChatRequest();
                    req.setMessage("Question");
                    if (id % 2 == 0) {
                        req.setArticleId(id);
                    } else {
                        req.setArticleSlug("slug-" + id);
                    }
                    service.chat(req);
                    assertTrue(service.articleCacheSize() <= 100,
                            "articleCache must never exceed 100 entries even during concurrent insertions");
                }));
            }
            for (Future<?> f : futures) {
                f.get();
            }
        } finally {
            pool.shutdownNow();
        }

        assertEquals(100, service.articleCacheSize(),
                "LRU cache must remain strictly capped at MAX_CACHED_ARTICLES (100)");

        // Verify 30-second TTL cache hit & expiration behavior for a single hot slug.
        ChatRequest hotReq = new ChatRequest();
        hotReq.setMessage("Summarize");
        hotReq.setArticleSlug("hot-breaking-story");

        service.chat(hotReq); // T0 -> cache miss (1 DB lookup)
        clock.advanceMillis(15_000L);
        service.chat(hotReq); // T0 + 15s -> cache hit (still 1 DB lookup)
        clock.advanceMillis(16_000L);
        service.chat(hotReq); // T0 + 31s -> expired (2nd DB lookup)

        verify(repo, times(2)).findBySlugAndStatus("hot-breaking-story", ArticleStatus.PUBLISHED);
    }
}
