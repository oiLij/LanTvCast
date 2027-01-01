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
    private final MediaType mediaType;

    public MediaItem(
            Uri videoUri,
            String displayName,
            long fileSizeBytes,
            String mimeType,
            String fileExtension,
            String streamToken) {
        this.videoUri = videoUri;
        this.displayName = displayName != null && !displayName.isEmpty() ? displayName : "media";
        this.fileSizeBytes = Math.max(0L, fileSizeBytes);
        this.mimeType = resolveMimeType(this.displayName, mimeType);
        this.mediaType = resolveMediaType(this.displayName, this.mimeType);
        this.fileExtension = sanitizeExtension(fileExtension, this.mediaType);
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
                : "media.mp4";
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

    public MediaType getMediaType() {
        return mediaType;
    }

    public boolean isSeekable() {
        return mediaType != MediaType.IMAGE;
    }

    public String getStreamPath() {
        return "/stream/" + streamToken + "/media." + fileExtension;
    }

    public static String generateStreamToken() {
        int val = RANDOM.nextInt();
        return String.format(Locale.US, "%08x", val);
    }

    public static boolean isSupportedMediaFile(String filename, String mimeType) {
        if (mimeType != null) {
            String lowerMime = mimeType.toLowerCase(Locale.US);
            if (lowerMime.startsWith("video/")
                    || lowerMime.startsWith("audio/")
                    || lowerMime.startsWith("image/")) {
                return true;
            }
        }
        return resolveMimeByExtension(filename) != null;
    }

    public static MediaType resolveMediaType(String filename, String mimeType) {
        String byExt = resolveMimeByExtension(filename);
        String effective = byExt != null ? byExt : mimeType;
        if (effective != null) {
            String lower = effective.toLowerCase(Locale.US);
            if (lower.startsWith("image/")) {
                return MediaType.IMAGE;
            }
            if (lower.startsWith("audio/")) {
                return MediaType.AUDIO;
            }
            if (lower.startsWith("video/")) {
                return MediaType.VIDEO;
            }
        }
        return MediaType.VIDEO;
    }

    public static String resolveMimeType(String filename, String fallback) {
        String byExt = resolveMimeByExtension(filename);
        if (byExt != null) {
            return byExt;
        }
        if (fallback != null) {
            String lower = fallback.toLowerCase(Locale.US);
            if (lower.startsWith("video/")
                    || lower.startsWith("audio/")
                    || lower.startsWith("image/")) {
                return fallback;
            }
        }
        return "video/mp4";
    }

    private static String resolveMimeByExtension(String filename) {
        if (filename == null) {
            return null;
        }
        String lower = filename.toLowerCase(Locale.US);
        // Video
        if (lower.endsWith(".mp4") || lower.endsWith(".m4v")) {
            return "video/mp4";
        } else if (lower.endsWith(".mkv")) {
            return "video/x-matroska";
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
        } else if (lower.endsWith(".3gp")) {
            return "video/3gpp";
        }
        // Audio
        if (lower.endsWith(".mp3")) {
            return "audio/mpeg";
        } else if (lower.endsWith(".flac")) {
            return "audio/flac";
        } else if (lower.endsWith(".m4a")) {
            return "audio/mp4";
        } else if (lower.endsWith(".aac")) {
            return "audio/aac";
        } else if (lower.endsWith(".wav")) {
            return "audio/wav";
        } else if (lower.endsWith(".ogg")) {
            return "audio/ogg";
        } else if (lower.endsWith(".opus")) {
            return "audio/opus";
        } else if (lower.endsWith(".wma")) {
            return "audio/x-ms-wma";
        }
        // Image
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) {
            return "image/jpeg";
        } else if (lower.endsWith(".png")) {
            return "image/png";
        } else if (lower.endsWith(".webp")) {
            return "image/webp";
        } else if (lower.endsWith(".gif")) {
            return "image/gif";
        } else if (lower.endsWith(".bmp")) {
            return "image/bmp";
        }
        return null;
    }

    public static String extractExtension(String filename, String mimeType) {
        if (filename != null) {
            int dot = filename.lastIndexOf('.');
            if (dot >= 0 && dot < filename.length() - 1) {
                String clean = filename.substring(dot + 1)
                        .toLowerCase(Locale.US)
                        .replaceAll("[^a-z0-9]", "");
                if (!clean.isEmpty()) {
                    return clean;
                }
            }
        }
        if (mimeType != null) {
            String lower = mimeType.toLowerCase(Locale.US);
            // Video
            if (lower.contains("matroska")) return "mkv";
            if (lower.contains("webm")) return "webm";
            if (lower.contains("msvideo")) return "avi";
            if (lower.contains("quicktime")) return "mov";
            if (lower.contains("mp2t")) return "ts";
            if (lower.contains("flv")) return "flv";
            if (lower.contains("wmv")) return "wmv";
            if (lower.contains("3gpp")) return "3gp";
            // Audio
            if (lower.equals("audio/mpeg") || lower.contains("mp3")) return "mp3";
            if (lower.contains("flac")) return "flac";
            if (lower.equals("audio/mp4")) return "m4a";
            if (lower.contains("aac")) return "aac";
            if (lower.contains("wav")) return "wav";
            if (lower.contains("ogg")) return "ogg";
            if (lower.contains("opus")) return "opus";
            if (lower.contains("wma")) return "wma";
            // Image
            if (lower.contains("jpeg") || lower.contains("jpg")) return "jpg";
            if (lower.contains("png")) return "png";
            if (lower.contains("webp")) return "webp";
            if (lower.contains("gif")) return "gif";
            if (lower.contains("bmp")) return "bmp";
        }
        return "mp4";
    }

    private static String sanitizeExtension(String ext, MediaType type) {
        if (ext != null) {
            String clean = ext.toLowerCase(Locale.US).replaceAll("[^a-z0-9]", "");
            if (!clean.isEmpty()) {
                return clean;
            }
        }
        if (type == MediaType.AUDIO) return "mp3";
        if (type == MediaType.IMAGE) return "jpg";
        return "mp4";
    }
}
