package com.oilij.lantvcast.model;

import android.net.Uri;

import org.json.JSONException;
import org.json.JSONObject;

public final class HistoryEntry {

    public static final long MIN_RESUME_MS = 10_000L;
    public static final long NEAR_END_MARGIN_MS = 15_000L;

    private final String uriString;
    private final String displayName;
    private final long fileSizeBytes;
    private final String mimeType;
    private final MediaType mediaType;
    private final long positionMs;
    private final long durationMs;
    private final long lastPlayedEpochMs;

    public HistoryEntry(
            String uriString,
            String displayName,
            long fileSizeBytes,
            String mimeType,
            long positionMs,
            long durationMs,
            long lastPlayedEpochMs) {
        this(uriString, displayName, fileSizeBytes, mimeType,
                MediaItem.resolveMediaType(displayName, mimeType),
                positionMs, durationMs, lastPlayedEpochMs);
    }

    public HistoryEntry(
            String uriString,
            String displayName,
            long fileSizeBytes,
            String mimeType,
            MediaType mediaType,
            long positionMs,
            long durationMs,
            long lastPlayedEpochMs) {
        this.uriString = uriString != null ? uriString : "";
        this.displayName = displayName != null && !displayName.isEmpty() ? displayName : "video";
        this.fileSizeBytes = Math.max(0L, fileSizeBytes);
        this.mimeType = mimeType != null && !mimeType.isEmpty() ? mimeType : "video/mp4";
        this.mediaType = mediaType != null ? mediaType : MediaType.VIDEO;
        this.positionMs = Math.max(0L, positionMs);
        this.durationMs = Math.max(0L, durationMs);
        this.lastPlayedEpochMs = Math.max(0L, lastPlayedEpochMs);
    }

    public String getUriString() {
        return uriString;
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

    public MediaType getMediaType() {
        return mediaType;
    }

    public long getPositionMs() {
        return positionMs;
    }

    public long getDurationMs() {
        return durationMs;
    }

    public long getLastPlayedEpochMs() {
        return lastPlayedEpochMs;
    }

    public boolean hasResumePosition() {
        return mediaType != MediaType.IMAGE
                && positionMs >= MIN_RESUME_MS
                && (durationMs <= 0L || positionMs < durationMs - NEAR_END_MARGIN_MS);
    }

    public boolean isWatched() {
        return mediaType != MediaType.IMAGE && durationMs > 0L && positionMs == 0L;
    }

    public int getProgressPercent() {
        if (durationMs <= 0L || positionMs <= 0L) {
            return 0;
        }
        long pct = Math.round((positionMs * 100.0) / durationMs);
        return (int) Math.max(0L, Math.min(100L, pct));
    }

    public MediaItem toMediaItem() {
        Uri uri = uriString.isEmpty() ? null : Uri.parse(uriString);
        return MediaItem.create(uri, displayName, fileSizeBytes, mimeType);
    }

    public JSONObject toJson() throws JSONException {
        JSONObject obj = new JSONObject();
        obj.put("uriString", uriString);
        obj.put("displayName", displayName);
        obj.put("fileSizeBytes", fileSizeBytes);
        obj.put("mimeType", mimeType);
        obj.put("mediaType", mediaType.name());
        obj.put("positionMs", positionMs);
        obj.put("durationMs", durationMs);
        obj.put("lastPlayedEpochMs", lastPlayedEpochMs);
        return obj;
    }

    public static HistoryEntry fromJson(JSONObject obj) {
        if (obj == null) {
            return null;
        }
        String uri = obj.optString("uriString", "");
        String name = obj.optString("displayName", "");
        if (uri.isEmpty() && name.isEmpty()) {
            return null;
        }
        MediaType type = MediaType.fromString(obj.optString("mediaType", "VIDEO"));
        return new HistoryEntry(
                uri,
                name,
                obj.optLong("fileSizeBytes", 0L),
                obj.optString("mimeType", "video/mp4"),
                type,
                obj.optLong("positionMs", 0L),
                obj.optLong("durationMs", 0L),
                obj.optLong("lastPlayedEpochMs", 0L)
        );
    }
}
