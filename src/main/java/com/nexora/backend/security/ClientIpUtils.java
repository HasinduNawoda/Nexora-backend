package com.nexora.backend.security;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Resolves the caller's IP address consistently across controllers, honoring
 * Cloudflare/proxy headers only when explicitly configured as trusted.
 */
public final class ClientIpUtils {

    private ClientIpUtils() {
    }

    public static String resolve(HttpServletRequest request, boolean trustProxyHeaders) {
        if (request == null) {
            return "unknown";
        }
        if (trustProxyHeaders) {
            String cfIp = request.getHeader("CF-Connecting-IP");
            if (cfIp != null && !cfIp.isBlank()) {
                return cfIp.trim();
            }
            String forwardedFor = request.getHeader("X-Forwarded-For");
            if (forwardedFor != null && !forwardedFor.isBlank()) {
                return forwardedFor.split(",")[0].trim();
            }
        }
        String remoteAddr = request.getRemoteAddr();
        return (remoteAddr != null && !remoteAddr.isBlank()) ? remoteAddr : "unknown";
    }
}
