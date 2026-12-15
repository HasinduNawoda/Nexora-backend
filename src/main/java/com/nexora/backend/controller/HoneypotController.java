package com.nexora.backend.controller;

import com.nexora.backend.security.ClientIpUtils;
import com.nexora.backend.service.LoginSecurityService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Decoy endpoints trapping automated vulnerability scanners and credential-stuffing bots,
 * plus an authenticated audit endpoint for inspecting recorded honeypot activity.
 */
@RestController
public class HoneypotController {

    private final LoginSecurityService loginSecurityService;
    private final boolean trustProxyHeaders;

    public HoneypotController(
            LoginSecurityService loginSecurityService,
            @Value("${chat.trust-proxy-headers:false}") boolean trustProxyHeaders) {
        this.loginSecurityService = loginSecurityService;
        this.trustProxyHeaders = trustProxyHeaders;
    }

    @RequestMapping({
            "/wp-login.php",
            "/wp-admin",
            "/wp-admin/**",
            "/.env",
            "/.git/config",
            "/xmlrpc.php",
            "/phpmyadmin",
            "/phpmyadmin/**",
            "/api/login",
            "/api/v1/auth/login",
            "/api/users/login",
            "/api/admin/config",
            "/actuator/env",
            "/actuator/heapdump"
    })
    public ResponseEntity<Map<String, String>> trapDecoyProbe(HttpServletRequest request) {
        String clientIp = ClientIpUtils.resolve(request, trustProxyHeaders);
        loginSecurityService.recordHoneypotTrigger(
                clientIp,
                "DECOY_ENDPOINT",
                request.getRequestURI(),
                request.getHeader("User-Agent"),
                null
        );
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(Map.of("error", "Not found"));
    }

    @GetMapping("/api/admin/security/events")
    public ResponseEntity<LoginSecurityService.SecuritySummary> getSecurityEvents() {
        return ResponseEntity.ok(loginSecurityService.getSecuritySummary());
    }
}
