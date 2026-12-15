package com.nexora.backend.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.ArrayList;
import java.util.List;

public class ChatRequest {

    @NotBlank(message = "Message is required")
    @Size(max = 1500, message = "Message must be under 1500 characters")
    private String message;

    private Long articleId;

    @Size(max = 200, message = "Invalid article slug")
    private String articleSlug;

    @Size(max = 2000, message = "Highlighted text must be under 2000 characters")
    private String highlightedText;

    @Valid
    @Size(max = 10, message = "History limit exceeded")
    private List<ChatHistoryItem> history = new ArrayList<>();

    public String getMessage() {
        return message;
    }

    public void setMessage(String message) {
        this.message = message;
    }

    public Long getArticleId() {
        return articleId;
    }

    public void setArticleId(Long articleId) {
        this.articleId = articleId;
    }

    public String getArticleSlug() {
        return articleSlug;
    }

    public void setArticleSlug(String articleSlug) {
        this.articleSlug = articleSlug;
    }

    public String getHighlightedText() {
        return highlightedText;
    }

    public void setHighlightedText(String highlightedText) {
        this.highlightedText = highlightedText;
    }

    public List<ChatHistoryItem> getHistory() {
        return history;
    }

    public void setHistory(List<ChatHistoryItem> history) {
        this.history = history != null ? history : new ArrayList<>();
    }
}
