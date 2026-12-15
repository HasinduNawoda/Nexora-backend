package com.nexora.backend.controller;

import com.nexora.backend.dto.ChatRequest;
import com.nexora.backend.dto.ChatResponse;
import com.nexora.backend.security.ClientIpUtils;
import com.nexora.backend.service.ChatRateLimiter;
import com.nexora.backend.service.ChatService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/chat")
public class ChatController {

    private final ChatService chatService;
    private final ChatRateLimiter rateLimiter;
    private final boolean trustProxyHeaders;

    public ChatController(
            ChatService chatService,
            ChatRateLimiter rateLimiter,
            @Value("${chat.trust-proxy-headers:false}") boolean trustProxyHeaders) {
        this.chatService = chatService;
        this.rateLimiter = rateLimiter;
        this.trustProxyHeaders = trustProxyHeaders;
    }

    @PostMapping
    public ResponseEntity<ChatResponse> chat(
            @Valid @RequestBody ChatRequest request,
            HttpServletRequest httpRequest) {
        rateLimiter.checkAllowed(ClientIpUtils.resolve(httpRequest, trustProxyHeaders));
        return ResponseEntity.ok(chatService.chat(request));
    }
}
