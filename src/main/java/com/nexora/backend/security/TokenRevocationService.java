package com.nexora.backend.security;

import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Tracks explicitly logged-out JWTs until their natural expiration so
 * signing out invalidates tokens server-side as well as in the browser.
 */
@Service
public class TokenRevocationService {

    private static final int MAX_REVOKED_TOKENS = 5_000;
    private static final long DEFAULT_TTL_MS = 24 * 60 * 60_000L;

    private final Clock clock;
    private final Map<String, Long> revokedTokenHashes = new LinkedHashMap<>(128, 0.75f, true);

    public TokenRevocationService() {
        this(Clock.systemUTC());
    }

    TokenRevocationService(Clock clock) {
        this.clock = clock;
    }

    public synchronized void revoke(String token, long expiresAtMs) {
        if (token == null || token.isBlank()) {
            return;
        }
        long now = clock.millis();
        long until = expiresAtMs > now ? expiresAtMs : now + DEFAULT_TTL_MS;
        pruneExpired(now);
        while (revokedTokenHashes.size() >= MAX_REVOKED_TOKENS) {
            Iterator<Map.Entry<String, Long>> it = revokedTokenHashes.entrySet().iterator();
            if (it.hasNext()) {
                it.next();
                it.remove();
            } else {
                break;
            }
        }
        revokedTokenHashes.put(sha256Hex(token), until);
    }

    public synchronized boolean isRevoked(String token) {
        if (token == null || token.isBlank()) {
            return false;
        }
        long now = clock.millis();
        String hash = sha256Hex(token);
        Long until = revokedTokenHashes.get(hash);
        if (until == null) {
            return false;
        }
        if (now >= until) {
            revokedTokenHashes.remove(hash);
            return false;
        }
        return true;
    }

    private void pruneExpired(long now) {
        revokedTokenHashes.entrySet().removeIf(entry -> now >= entry.getValue());
    }

    private String sha256Hex(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
