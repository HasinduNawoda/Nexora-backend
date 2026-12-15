package com.nexora.backend.dto;

import java.util.ArrayList;
import java.util.List;

public class ChatResponse {

    private String reply;
    private List<ChatSource> sources = new ArrayList<>();

    public ChatResponse() {
    }

    public ChatResponse(String reply, List<ChatSource> sources) {
        this.reply = reply;
        this.sources = sources != null ? sources : new ArrayList<>();
    }

    public String getReply() {
        return reply;
    }

    public void setReply(String reply) {
        this.reply = reply;
    }

    public List<ChatSource> getSources() {
        return sources;
    }

    public void setSources(List<ChatSource> sources) {
        this.sources = sources != null ? sources : new ArrayList<>();
    }
}
