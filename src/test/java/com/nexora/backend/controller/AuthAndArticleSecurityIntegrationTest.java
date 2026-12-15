package com.nexora.backend.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexora.backend.config.SecurityConfig;
import com.nexora.backend.entity.Admin;
import com.nexora.backend.entity.Article;
import com.nexora.backend.entity.ArticleStatus;
import com.nexora.backend.exception.GlobalExceptionHandler;
import com.nexora.backend.repository.AdminRepository;
import com.nexora.backend.repository.ArticleRepository;
import com.nexora.backend.repository.CategoryRepository;
import com.nexora.backend.security.JwtFilter;
import com.nexora.backend.security.JwtUtil;
import com.nexora.backend.service.LoginSecurityService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(controllers = {AuthController.class, HoneypotController.class, ArticleController.class})
@Import({
        SecurityConfig.class,
        JwtFilter.class,
        GlobalExceptionHandler.class,
        LoginSecurityService.class
})
@TestPropertySource(properties = {
        "chat.trust-proxy-headers=false"
})
class AuthAndArticleSecurityIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private LoginSecurityService loginSecurityService;

    @MockitoBean
    private AdminRepository adminRepository;

    @MockitoBean
    private ArticleRepository articleRepository;

    @MockitoBean
    private CategoryRepository categoryRepository;

    @MockitoBean
    private JwtUtil jwtUtil;

    private Article publishedArticle;
    private Article draftArticle;

    @BeforeEach
    void setUp() {
        Admin admin = new Admin();
        admin.setId(1L);
        admin.setUsername("nexora_admin");
        admin.setPasswordHash(passwordEncoder.encode("StrongSecret#2026"));

        when(adminRepository.findByUsername("nexora_admin")).thenReturn(Optional.of(admin));
        when(jwtUtil.generateToken("nexora_admin")).thenReturn("mock-jwt-token");
        when(jwtUtil.isTokenValid("valid-admin-jwt")).thenReturn(true);
        when(jwtUtil.extractUsername("valid-admin-jwt")).thenReturn("nexora_admin");

        publishedArticle = new Article();
        publishedArticle.setId(1L);
        publishedArticle.setSlug("public-ai-post");
        publishedArticle.setTitle("Public AI Post");
        publishedArticle.setContent("Public content");
        publishedArticle.setDate(LocalDate.of(2026, 12, 15));
        publishedArticle.setStatus(ArticleStatus.PUBLISHED);
        publishedArticle.setViews(5L);

        draftArticle = new Article();
        draftArticle.setId(2L);
        draftArticle.setSlug("secret-draft-post");
        draftArticle.setTitle("Secret Draft");
        draftArticle.setContent("Confidential unreleased news");
        draftArticle.setDate(LocalDate.of(2026, 12, 15));
        draftArticle.setStatus(ArticleStatus.DRAFT);
        draftArticle.setViews(0L);

        when(articleRepository.findByStatus(ArticleStatus.PUBLISHED)).thenReturn(List.of(publishedArticle));
        when(articleRepository.findAll()).thenReturn(List.of(publishedArticle, draftArticle));
        when(articleRepository.findBySlugAndStatus("public-ai-post", ArticleStatus.PUBLISHED))
                .thenReturn(Optional.of(publishedArticle));
        when(articleRepository.findBySlugAndStatus("secret-draft-post", ArticleStatus.PUBLISHED))
                .thenReturn(Optional.empty());
        when(articleRepository.findBySlug("secret-draft-post")).thenReturn(Optional.of(draftArticle));
        when(articleRepository.searchByStatusAndQuery(ArticleStatus.PUBLISHED, "secret"))
                .thenReturn(List.of());
    }

    @Test
    void formFieldHoneypotQuarantinesBotIpAndBlocksSubsequentAttemptsEvenWithSpoofedHeader() throws Exception {
        String botBody = objectMapper.writeValueAsString(Map.of(
                "username", "nexora_admin",
                "password", "StrongSecret#2026",
                "website", "http://spam-bot.invalid"
        ));

        mockMvc.perform(post("/api/auth/login")
                        .with(req -> { req.setRemoteAddr("198.51.100.77"); return req; })
                        .header("CF-Connecting-IP", "1.1.1.1")
                        .header("User-Agent", "AutoBot/9.0")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(botBody))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("Invalid username or password"));

        assertTrue(loginSecurityService.isQuarantined("198.51.100.77"));
        assertFalse(loginSecurityService.isQuarantined("1.1.1.1"));

        String realBody = objectMapper.writeValueAsString(Map.of(
                "username", "nexora_admin",
                "password", "StrongSecret#2026"
        ));

        mockMvc.perform(post("/api/auth/login")
                        .with(req -> { req.setRemoteAddr("198.51.100.77"); return req; })
                        .header("CF-Connecting-IP", "2.2.2.2")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(realBody))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.error", containsString("blocked")));
    }

    @Test
    void decoyEndpointTrapsVulnerabilityScannerAndQuarantinesIp() throws Exception {
        mockMvc.perform(get("/wp-login.php")
                        .with(req -> { req.setRemoteAddr("198.51.100.88"); return req; })
                        .header("User-Agent", "Nuclei-Scanner"))
                .andExpect(status().isNotFound());

        assertTrue(loginSecurityService.isQuarantined("198.51.100.88"));

        String validBody = objectMapper.writeValueAsString(Map.of(
                "username", "nexora_admin",
                "password", "StrongSecret#2026"
        ));

        mockMvc.perform(post("/api/auth/login")
                        .with(req -> { req.setRemoteAddr("198.51.100.88"); return req; })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validBody))
                .andExpect(status().isTooManyRequests());
    }

    @Test
    void failedLoginsTriggerLockoutWhileValidUserFromCleanIpSucceeds() throws Exception {
        String badBody = objectMapper.writeValueAsString(Map.of(
                "username", "nexora_admin",
                "password", "wrong-pass"
        ));

        for (int i = 0; i < 5; i++) {
            mockMvc.perform(post("/api/auth/login")
                            .with(req -> { req.setRemoteAddr("198.51.100.99"); return req; })
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(badBody))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.error").value("Invalid username or password"));
        }

        String validBody = objectMapper.writeValueAsString(Map.of(
                "username", "nexora_admin",
                "password", "StrongSecret#2026"
        ));

        mockMvc.perform(post("/api/auth/login")
                        .with(req -> { req.setRemoteAddr("198.51.100.99"); return req; })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validBody))
                .andExpect(status().isTooManyRequests());

        mockMvc.perform(post("/api/auth/login")
                        .with(req -> { req.setRemoteAddr("203.0.113.44"); return req; })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token").value("mock-jwt-token"));
    }

    @Test
    void anonymousCallersCannotAccessDraftsOrInternalAuthDiagnosticsAndAdminCan() throws Exception {
        mockMvc.perform(get("/api/articles"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].slug").value("public-ai-post"));

        mockMvc.perform(get("/api/articles/secret-draft-post"))
                .andExpect(status().isNotFound());
        verify(articleRepository, never()).save(draftArticle);

        mockMvc.perform(get("/api/articles/search").param("query", "secret"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(0)));

        // Protected audit endpoint returns generic Unauthorized without leaking JWT internals + sets security headers
        mockMvc.perform(get("/api/admin/security/events")
                        .header("Authorization", "Bearer invalid.jwt.token"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("Unauthorized"))
                .andExpect(header().string("X-Frame-Options", "DENY"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"));

        // Authenticated admin sees all articles (published + drafts) and can inspect honeypot audit log
        mockMvc.perform(get("/api/articles")
                        .header("Authorization", "Bearer valid-admin-jwt"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)));

        mockMvc.perform(get("/api/admin/security/events")
                        .header("Authorization", "Bearer valid-admin-jwt"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.recentEvents").isArray());
    }
}
