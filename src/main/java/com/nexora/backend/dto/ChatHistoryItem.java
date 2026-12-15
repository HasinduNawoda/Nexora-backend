package com.nexora.backend.dto;

import jakarta.validation.constraints.Size;

public class ChatHistoryItem {

    @Size(max = 20, message = "Role is too long")
    private String role;

    @Size(max = 1000, message = "History item text must be under 1000 characters")
    private String text;

    public ChatHistoryItem() {
    }

    public ChatHistoryItem(String role, String text) {
        this.role = role;
        this.text = text;
    }

    public String getRole() {
        return role;
    }

    public void setRole(String role) {
        this.role = role;
    }

    public String getText() {
        return text;
    }

    public void setText(String text) {
        this.text = text;
    }
}
