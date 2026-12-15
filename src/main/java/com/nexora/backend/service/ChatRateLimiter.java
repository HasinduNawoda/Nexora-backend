package com.nexora.backend.service;

import com.nexora.backend.exception.RateLimitExceededException;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * In-memory per-IP and global sliding-window rate limiter with bounded map size
 * to protect the public chat endpoint from abuse and memory exhaustion.
 */
@Component
public class ChatRateLimiter {

    private static final int MAX_REQUESTS_PER_IP_PER_WINDOW = 20;
    private static final int MAX_GLOBAL_REQUESTS_PER_WINDOW = 180;
    private static final long WINDOW_MS = 60_000L;
    private static final int MAX_TRACKED_CLIENTS = 10_000;
    private static final int CLEANUP_EVERY_N_CALLS = 100;

    private final ConcurrentHashMap<String, Deque<Long>> requestTimestamps = new ConcurrentHashMap<>();
    private final Deque<Long> globalTimestamps = new ArrayDeque<>();
    private final AtomicInteger callCounter = new AtomicInteger(0);

    public void checkAllowed(String clientKey) {
        long now = System.currentTimeMillis();
        long cutoff = now - WINDOW_MS;

        if (requestTimestamps.size() >= MAX_TRACKED_CLIENTS && !requestTimestamps.containsKey(clientKey)) {
            evictStaleEntries(cutoff);
            if (requestTimestamps.size() >= MAX_TRACKED_CLIENTS) {
                throw new RateLimitExceededException(
                        "Ema is handling peak traffic right now. Please try again shortly."
                );
            }
        }

        Deque<Long> timestamps = requestTimestamps.computeIfAbsent(clientKey, k -> new ArrayDeque<>());

        // Pre-check per-IP before consuming global quota so one noisy IP cannot starve other users.
        synchronized (timestamps) {
            pruneOld(timestamps, cutoff);
            if (timestamps.size() >= MAX_REQUESTS_PER_IP_PER_WINDOW) {
                throw new RateLimitExceededException(
                        "You are sending messages too quickly. Please wait a moment and try again."
                );
            }
        }

        synchronized (globalTimestamps) {
            pruneOld(globalTimestamps, cutoff);
            if (globalTimestamps.size() >= MAX_GLOBAL_REQUESTS_PER_WINDOW) {
                throw new RateLimitExceededException(
                        "Ema is very busy right now. Please try again in a moment."
                );
            }
            globalTimestamps.addLast(now);
        }

        synchronized (timestamps) {
            pruneOld(timestamps, cutoff);
            if (timestamps.size() >= MAX_REQUESTS_PER_IP_PER_WINDOW) {
                throw new RateLimitExceededException(
                        "You are sending messages too quickly. Please wait a moment and try again."
                );
            }
            timestamps.addLast(now);
        }

        if (callCounter.incrementAndGet() % CLEANUP_EVERY_N_CALLS == 0) {
            evictStaleEntries(cutoff);
        }
    }

    private void pruneOld(Deque<Long> timestamps, long cutoff) {
        while (!timestamps.isEmpty() && timestamps.peekFirst() < cutoff) {
            timestamps.pollFirst();
        }
    }

    private void evictStaleEntries(long cutoff) {
        requestTimestamps.entrySet().removeIf(entry -> {
            Deque<Long> timestamps = entry.getValue();
            synchronized (timestamps) {
                pruneOld(timestamps, cutoff);
                return timestamps.isEmpty();
            }
        });
    }
}
