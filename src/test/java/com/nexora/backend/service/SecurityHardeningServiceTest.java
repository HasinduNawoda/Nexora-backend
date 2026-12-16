package com.nexora.backend.service;

import com.nexora.backend.entity.NewsItem;
import com.nexora.backend.repository.NewsItemRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class SecurityHardeningServiceTest {

    @Test
    void tokenEncryptionRejectsEmptyOrShortKeyAndRoundTripsValidKey() {
        TokenEncryptionService emptyKeyService = new TokenEncryptionService();
        ReflectionTestUtils.setField(emptyKeyService, "encryptionKey", "");
        assertThrows(IllegalStateException.class, () -> emptyKeyService.encrypt("secret-oauth-token"));

        TokenEncryptionService shortKeyService = new TokenEncryptionService();
        ReflectionTestUtils.setField(shortKeyService, "encryptionKey", "too-short");
        assertThrows(IllegalStateException.class, () -> shortKeyService.encrypt("secret-oauth-token"));

        TokenEncryptionService validService = new TokenEncryptionService();
        ReflectionTestUtils.setField(validService, "encryptionKey", "NexoraStrongAESKey2026!@#");
        String cipher = validService.encrypt("ya29.test-token");
        assertNotNull(cipher);
        assertEquals("ya29.test-token", validService.decrypt(cipher));
    }

    @Test
    void gmailSenderSanitizerDropsQueryInjectionPayloads() {
        List<String> sanitized = GmailService.sanitizeSenders(List.of(
                "@openai.com",
                "digest@techcrunch.com",
                "from:me is:unread",
                "bad) OR (subject:password",
                "invalid space@domain.com"
        ));
        assertEquals(List.of("@openai.com", "digest@techcrunch.com"), sanitized);
    }

    @SuppressWarnings("unchecked")
    @Test
    void newsServiceClampsNegativePageAndOversizedPageSize() {
        NewsItemRepository repo = mock(NewsItemRepository.class);
        when(repo.findAll(any(Specification.class), any(Pageable.class))).thenReturn(Page.empty());

        NewsService newsService = new NewsService(repo);
        newsService.getNewsItems("ai", null, null, null, -5, 50000);

        ArgumentCaptor<Pageable> pageableCaptor = ArgumentCaptor.forClass(Pageable.class);
        verify(repo).findAll(any(Specification.class), pageableCaptor.capture());

        assertEquals(0, pageableCaptor.getValue().getPageNumber());
        assertEquals(100, pageableCaptor.getValue().getPageSize());
    }
}
