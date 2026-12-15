package com.nexora.backend.controller;

import com.nexora.backend.dto.LoginRequest;
import com.nexora.backend.dto.LoginResponse;
import com.nexora.backend.repository.AdminRepository;
import com.nexora.backend.security.ClientIpUtils;
import com.nexora.backend.security.JwtUtil;
import com.nexora.backend.service.LoginSecurityService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    // Valid BCrypt hash used only when username is not found, eliminating username-enumeration timing leaks.
    private static final String DUMMY_BCRYPT_HASH =
            "$2a$10$N9qo8uLOickgx2ZMRZoMyeIjZAgcfl7p92ldGxad68LJZdL17lhWy";

    private final AdminRepository adminRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtUtil jwtUtil;
    private final LoginSecurityService loginSecurityService;
    private final boolean trustProxyHeaders;

    public AuthController(
            AdminRepository adminRepository,
            PasswordEncoder passwordEncoder,
            JwtUtil jwtUtil,
            LoginSecurityService loginSecurityService,
            @Value("${chat.trust-proxy-headers:false}") boolean trustProxyHeaders) {
        this.adminRepository = adminRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtUtil = jwtUtil;
        this.loginSecurityService = loginSecurityService;
        this.trustProxyHeaders = trustProxyHeaders;
    }

    @PostMapping("/login")
    public ResponseEntity<?> login(
            @Valid @RequestBody LoginRequest request,
            HttpServletRequest httpRequest) {
        String clientIp = ClientIpUtils.resolve(httpRequest, trustProxyHeaders);
        String username = request.getUsername().trim();

        loginSecurityService.checkLoginAllowed(clientIp, username);

        // Form-field honeypot: bots populating the hidden field get a generic 401 and an IP quarantine.
        if (request.getWebsite() != null && !request.getWebsite().isBlank()) {
            loginSecurityService.recordHoneypotTrigger(
                    clientIp,
                    "FORM_FIELD_TRAP",
                    "/api/auth/login",
                    httpRequest.getHeader("User-Agent"),
                    username
            );
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("error", "Invalid username or password"));
        }

        var adminOpt = adminRepository.findByUsername(username);
        String targetHash = adminOpt.map(a -> a.getPasswordHash()).orElse(DUMMY_BCRYPT_HASH);
        boolean passwordMatches = passwordEncoder.matches(request.getPassword(), targetHash);

        if (adminOpt.isPresent() && passwordMatches) {
            loginSecurityService.recordSuccessfulLogin(clientIp, username);
            String token = jwtUtil.generateToken(adminOpt.get().getUsername());
            return ResponseEntity.ok(new LoginResponse(token));
        }

        loginSecurityService.recordFailedAttempt(clientIp, username);
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(Map.of("error", "Invalid username or password"));
    }
}
