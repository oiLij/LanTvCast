package com.oilij.lantvcast.model;

import android.net.Uri;

import java.security.SecureRandom;
import java.util.Locale;

public final class MediaItem {

    private static final SecureRandom RANDOM = new SecureRandom();

    private final Uri videoUri;
    private final String displayName;
    private final long fileSizeBytes;
    private final String mimeType;
    private final String fileExtension;
    private final String streamToken;

    public MediaItem(
            Uri videoUri,
            String displayName,
            long fileSizeBytes,
            String mimeType,
            String fileExtension,
            String streamToken) {
        this.videoUri = videoUri;
        this.displayName = displayName != null && !displayName.isEmpty() ? displayName : "video";
        this.fileSizeBytes = Math.max(0L, fileSizeBytes);
        this.fileExtension = sanitizeExtension(fileExtension);
        this.mimeType = resolveMimeType(this.displayName, mimeType);
        this.streamToken = (streamToken != null && !streamToken.isEmpty())
                ? streamToken
                : generateStreamToken();
    }

    public static MediaItem create(
            Uri videoUri,
            String displayName,
            long fileSizeBytes,
            String detectedMimeType) {
        String safeName = (displayName != null && !displayName.trim().isEmpty())
                ? displayName.trim()
                : "video.mp4";
        String resolvedMime = resolveMimeType(safeName, detectedMimeType);
        String ext = extractExtension(safeName, resolvedMime);
        return new MediaItem(
                videoUri,
                safeName,
                fileSizeBytes,
                resolvedMime,
                ext,
                generateStreamToken()
        );
    }

    public Uri getVideoUri() {
        return videoUri;
    }

    public String getDisplayName() {
        return displayName;
    }

    public long getFileSizeBytes() {
        return fileSizeBytes;
    }

    public String getMimeType() {
        return mimeType;
    }

    public String getFileExtension() {
        return fileExtension;
    }

    public String getStreamToken() {
        return streamToken;
    }

    public String getStreamPath() {
        return "/stream/" + streamToken + "/video." + fileExtension;
    }

    public static String generateStreamToken() {
        int val = RANDOM.nextInt();
        return String.format(Locale.US, "%08x", val);
    }

    public static String resolveMimeType(String filename, String fallback) {
        String lower = filename == null ? "" : filename.toLowerCase(Locale.US);
        if (lower.endsWith(".mkv")) {
            return "video/x-matroska";
        } else if (lower.endsWith(".mp4") || lower.endsWith(".m4v")) {
            return "video/mp4";
        } else if (lower.endsWith(".webm")) {
            return "video/webm";
        } else if (lower.endsWith(".avi")) {
            return "video/x-msvideo";
        } else if (lower.endsWith(".mov")) {
            return "video/quicktime";
        } else if (lower.endsWith(".ts") || lower.endsWith(".m2ts")) {
            return "video/mp2t";
        } else if (lower.endsWith(".flv")) {
            return "video/x-flv";
        } else if (lower.endsWith(".wmv")) {
            return "video/x-ms-wmv";
        }
        if (fallback != null && fallback.startsWith("video/")) {
            return fallback;
        }
        return "video/mp4";
    }

    public static String extractExtension(String filename, String mimeType) {
        if (filename != null) {
            int dot = filename.lastIndexOf('.');
            if (dot >= 0 && dot < filename.length() - 1) {
                String ext = sanitizeExtension(filename.substring(dot + 1));
                if (!ext.isEmpty()) {
                    return ext;
                }
            }
        }
        if (mimeType != null) {
            String lower = mimeType.toLowerCase(Locale.US);
            if (lower.contains("matroska")) return "mkv";
            if (lower.contains("webm")) return "webm";
            if (lower.contains("msvideo")) return "avi";
            if (lower.contains("quicktime")) return "mov";
            if (lower.contains("mp2t")) return "ts";
            if (lower.contains("flv")) return "flv";
            if (lower.contains("wmv")) return "wmv";
        }
        return "mp4";
    }

    private static String sanitizeExtension(String ext) {
        if (ext == null) return "mp4";
        String clean = ext.toLowerCase(Locale.US).replaceAll("[^a-z0-9]", "");
        return clean.isEmpty() ? "mp4" : clean;
    }
}
