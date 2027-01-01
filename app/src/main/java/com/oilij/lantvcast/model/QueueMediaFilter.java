package com.oilij.lantvcast.model;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public enum QueueMediaFilter {
    ALL("all", "All"),
    VIDEOS_ONLY("videos_only", "Videos Only"),
    AUDIO_ONLY("audio_only", "Audio Only"),
    PHOTOS_ONLY("photos_only", "Photos Only");

    private static final Set<String> VIDEO_EXTENSIONS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "mp4", "mkv", "m4v", "webm", "avi", "mov", "ts", "m2ts"
    )));

    private static final Set<String> AUDIO_EXTENSIONS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "mp3", "flac", "m4a", "aac", "ogg", "opus", "wav"
    )));

    private static final Set<String> PHOTO_EXTENSIONS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "jpg", "jpeg", "png", "webp", "gif", "bmp"
    )));

    private final String id;
    private final String label;

    QueueMediaFilter(String id, String label) {
        this.id = id;
        this.label = label;
    }

    public String getId() {
        return id;
    }

    public String getLabel() {
        return label;
    }

    public String formatCountLabel(int count) {
        return label + " (" + Math.max(0, count) + ")";
    }

    public boolean matches(MediaItem item) {
        if (item == null) {
            return false;
        }
        if (this == ALL) {
            return true;
        }
        String nameExt = extractExtensionOnly(item.getDisplayName());
        if (!nameExt.isEmpty()) {
            return matchesExtension(nameExt);
        }
        String ext = item.getFileExtension() != null
                ? item.getFileExtension().toLowerCase(Locale.US)
                : "";
        if (!ext.isEmpty() && matchesExtension(ext)) {
            return true;
        }
        MediaType type = item.getMediaType();
        if (this == VIDEOS_ONLY) {
            return type == MediaType.VIDEO && (ext.isEmpty() || VIDEO_EXTENSIONS.contains(ext));
        }
        if (this == AUDIO_ONLY) {
            return type == MediaType.AUDIO && (ext.isEmpty() || AUDIO_EXTENSIONS.contains(ext));
        }
        if (this == PHOTOS_ONLY) {
            return type == MediaType.IMAGE && (ext.isEmpty() || PHOTO_EXTENSIONS.contains(ext));
        }
        return false;
    }

    public boolean matchesFile(String filename, String mimeType) {
        if (this == ALL) {
            return MediaItem.isSupportedMediaFile(filename, mimeType);
        }
        String ext = extractExtensionOnly(filename);
        if (!ext.isEmpty()) {
            return matchesExtension(ext);
        }
        if (mimeType != null) {
            String lowerMime = mimeType.toLowerCase(Locale.US);
            if (this == VIDEOS_ONLY) {
                return lowerMime.startsWith("video/");
            }
            if (this == AUDIO_ONLY) {
                return lowerMime.startsWith("audio/");
            }
            if (this == PHOTOS_ONLY) {
                return lowerMime.startsWith("image/");
            }
        }
        return false;
    }

    private boolean matchesExtension(String ext) {
        if (ext == null || ext.isEmpty()) {
            return false;
        }
        String lower = ext.toLowerCase(Locale.US);
        if (this == VIDEOS_ONLY) {
            return VIDEO_EXTENSIONS.contains(lower);
        }
        if (this == AUDIO_ONLY) {
            return AUDIO_EXTENSIONS.contains(lower);
        }
        if (this == PHOTOS_ONLY) {
            return PHOTO_EXTENSIONS.contains(lower);
        }
        return VIDEO_EXTENSIONS.contains(lower)
                || AUDIO_EXTENSIONS.contains(lower)
                || PHOTO_EXTENSIONS.contains(lower);
    }

    public List<MediaItem> filter(List<MediaItem> items) {
        if (items == null || items.isEmpty()) {
            return Collections.emptyList();
        }
        List<MediaItem> filtered = new ArrayList<>(items.size());
        for (MediaItem item : items) {
            if (matches(item)) {
                filtered.add(item);
            }
        }
        return filtered;
    }

    public int countMatching(List<MediaItem> items) {
        if (items == null || items.isEmpty()) {
            return 0;
        }
        int count = 0;
        for (MediaItem item : items) {
            if (matches(item)) {
                count++;
            }
        }
        return count;
    }

    private static String extractExtensionOnly(String filename) {
        if (filename == null) {
            return "";
        }
        int dot = filename.lastIndexOf('.');
        if (dot < 0 || dot >= filename.length() - 1) {
            return "";
        }
        return filename.substring(dot + 1)
                .toLowerCase(Locale.US)
                .replaceAll("[^a-z0-9]", "");
    }

    public static QueueMediaFilter fromId(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return ALL;
        }
        String normalized = raw.trim().toLowerCase(Locale.US);
        for (QueueMediaFilter filter : values()) {
            if (filter.id.equals(normalized) || filter.name().toLowerCase(Locale.US).equals(normalized)) {
                return filter;
            }
        }
        return ALL;
    }
}
