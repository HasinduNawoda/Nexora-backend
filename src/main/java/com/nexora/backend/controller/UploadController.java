package com.nexora.backend.controller;

import com.nexora.backend.service.CloudinaryService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@RestController
@RequestMapping("/api/admin/upload")
public class UploadController {

    private static final Logger log = LoggerFactory.getLogger(UploadController.class);
    private static final long MAX_UPLOAD_BYTES = 10L * 1024 * 1024; // 10 MB

    private static final Set<String> ALLOWED_CONTENT_TYPES = Set.of(
            "image/jpeg",
            "image/jpg",
            "image/png",
            "image/webp",
            "image/gif",
            "video/mp4",
            "video/webm",
            "audio/mpeg",
            "audio/mp3",
            "audio/wav",
            "audio/x-wav",
            "audio/ogg",
            "audio/mp4",
            "audio/webm"
    );

    private static final Set<String> BLOCKED_EXTENSIONS = Set.of(
            ".svg", ".html", ".htm", ".xhtml", ".js", ".mjs", ".jsp", ".php", ".exe", ".sh", ".bat"
    );

    private final CloudinaryService cloudinaryService;

    public UploadController(CloudinaryService cloudinaryService) {
        this.cloudinaryService = cloudinaryService;
    }

    @PostMapping
    public ResponseEntity<?> uploadFile(@RequestParam("file") MultipartFile file) {
        if (file == null || file.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", "File must not be empty"));
        }
        if (file.getSize() > MAX_UPLOAD_BYTES) {
            return ResponseEntity.badRequest().body(Map.of("error", "File size exceeds 10 MB limit"));
        }

        String contentType = file.getContentType() != null
                ? file.getContentType().trim().toLowerCase(Locale.ROOT)
                : "";
        if (!ALLOWED_CONTENT_TYPES.contains(contentType)) {
            return ResponseEntity.badRequest().body(Map.of("error", "Unsupported file type."));
        }

        String filename = file.getOriginalFilename();
        if (filename != null) {
            String lowerName = filename.trim().toLowerCase(Locale.ROOT);
            for (String blockedExt : BLOCKED_EXTENSIONS) {
                if (lowerName.endsWith(blockedExt)) {
                    return ResponseEntity.badRequest().body(Map.of("error", "Unsupported file extension."));
                }
            }
        }

        try {
            String url = cloudinaryService.uploadFile(file);
            return ResponseEntity.ok(Map.of("url", url));
        } catch (IOException e) {
            log.warn("Media upload failed: {}", e.getMessage());
            return ResponseEntity.status(500).body(Map.of("error", "Upload failed. Please try again."));
        }
    }
}
