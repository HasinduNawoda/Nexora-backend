package com.nexora.backend.dto;

public class ChatSource {

    /**
     * One of: CURRENT_ARTICLE, NEXORA_ARTICLE, WEB
     */
    private String type;
    private String title;
    private String url;

    public ChatSource() {
    }

    public ChatSource(String type, String title, String url) {
        this.type = type;
        this.title = title;
        this.url = url;
    }

    public String getType() {
        return type;
    }

    public void setType(String type) {
        this.type = type;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public String getUrl() {
        return url;
    }

    public void setUrl(String url) {
        this.url = url;
    }
}
