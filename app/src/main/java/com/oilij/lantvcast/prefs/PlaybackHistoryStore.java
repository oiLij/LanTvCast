package com.oilij.lantvcast.prefs;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Looper;
import android.os.SystemClock;

import com.oilij.lantvcast.model.HistoryEntry;
import com.oilij.lantvcast.model.MediaItem;
import com.oilij.lantvcast.model.MediaType;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

public final class PlaybackHistoryStore {

    private static final String PREFS_NAME = "lantvcast_history_prefs";
    private static final String KEY_HISTORY_JSON = "playback_history_json";
    private static final int MAX_RECORDS = 50;
    private static final long MIN_PROGRESS_MS = HistoryEntry.MIN_RESUME_MS;
    private static final long NEAR_END_MS = HistoryEntry.NEAR_END_MARGIN_MS;
    private static final long PERIODIC_SAVE_INTERVAL_MS = 5_000L;

    private static final Comparator<HistoryEntry> BY_RECENT_DESC = (a, b) ->
            Long.compare(b.getLastPlayedEpochMs(), a.getLastPlayedEpochMs());

    private final SharedPreferences prefs;
    private final List<HistoryEntry> entries = new ArrayList<>();
    private long lastPeriodicWriteElapsedMs = 0L;
    private String lastPeriodicWriteKey = "";

    public PlaybackHistoryStore(Context context) {
        this.prefs = context.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        loadFromPrefsLocked();
    }

    public synchronized List<HistoryEntry> getRecent(int limit) {
        if (limit <= 0 || entries.isEmpty()) {
            return Collections.emptyList();
        }
        int count = Math.min(limit, entries.size());
        return new ArrayList<>(entries.subList(0, count));
    }

    public synchronized HistoryEntry findEntry(MediaItem item) {
        if (item == null || item.getMediaType() == MediaType.IMAGE) {
            return null;
        }
        String uriStr = item.getVideoUri() != null ? item.getVideoUri().toString() : "";
        int idx = findIndexLocked(uriStr, item.getDisplayName(), item.getFileSizeBytes());
        return idx >= 0 ? entries.get(idx) : null;
    }

    public synchronized HistoryEntry findEntry(String uriString, String displayName, long fileSizeBytes) {
        int idx = findIndexLocked(uriString, displayName, fileSizeBytes);
        return idx >= 0 ? entries.get(idx) : null;
    }

    public synchronized long getSavedPositionMs(MediaItem item) {
        if (item == null || item.getMediaType() == MediaType.IMAGE) {
            return 0L;
        }
        HistoryEntry entry = findEntry(item);
        return (entry != null && entry.hasResumePosition()) ? entry.getPositionMs() : 0L;
    }

    public synchronized void recordStarted(MediaItem item) {
        if (item == null || item.getMediaType() == MediaType.IMAGE) {
            return;
        }
        String uriStr = item.getVideoUri() != null ? item.getVideoUri().toString() : "";
        if (uriStr.isEmpty() && item.getDisplayName().isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        int idx = findIndexLocked(uriStr, item.getDisplayName(), item.getFileSizeBytes());
        HistoryEntry updated;
        if (idx >= 0) {
            HistoryEntry existing = entries.get(idx);
            updated = new HistoryEntry(
                    !uriStr.isEmpty() ? uriStr : existing.getUriString(),
                    item.getDisplayName(),
                    item.getFileSizeBytes() > 0L ? item.getFileSizeBytes() : existing.getFileSizeBytes(),
                    item.getMimeType(),
                    item.getMediaType(),
                    existing.getPositionMs(),
                    existing.getDurationMs(),
                    now
            );
            entries.set(idx, updated);
        } else {
            updated = new HistoryEntry(
                    uriStr,
                    item.getDisplayName(),
                    item.getFileSizeBytes(),
                    item.getMimeType(),
                    item.getMediaType(),
                    0L,
                    0L,
                    now
            );
            entries.add(0, updated);
        }
        sortAndTrimLocked();
        persistLocked();
    }

    public synchronized void recordProgressPeriodic(MediaItem item, long positionMs, long durationMs) {
        if (item == null || item.getMediaType() == MediaType.IMAGE || positionMs < MIN_PROGRESS_MS) {
            return;
        }
        boolean completed = isCompletedPosition(positionMs, durationMs);
        String key = buildSignatureKey(
                item.getVideoUri() != null ? item.getVideoUri().toString() : "",
                item.getDisplayName(),
                item.getFileSizeBytes());
        long nowElapsed = SystemClock.elapsedRealtime();
        boolean keyChanged = !key.equals(lastPeriodicWriteKey);
        if (!completed && !keyChanged && (nowElapsed - lastPeriodicWriteElapsedMs) < PERIODIC_SAVE_INTERVAL_MS) {
            return;
        }
        lastPeriodicWriteElapsedMs = nowElapsed;
        lastPeriodicWriteKey = key;
        recordProgress(item, positionMs, durationMs);
    }

    public synchronized void recordProgress(MediaItem item, long positionMs, long durationMs) {
        if (item == null || item.getMediaType() == MediaType.IMAGE || positionMs < MIN_PROGRESS_MS) {
            // STRICT GUARD: Skip photos and never overwrite valid resume positions with <10s polls.
            return;
        }
        String uriStr = item.getVideoUri() != null ? item.getVideoUri().toString() : "";
        if (uriStr.isEmpty() && item.getDisplayName().isEmpty()) {
            return;
        }

        int idx = findIndexLocked(uriStr, item.getDisplayName(), item.getFileSizeBytes());
        HistoryEntry existing = idx >= 0 ? entries.get(idx) : null;
        long effectiveDuration = durationMs > 0L
                ? durationMs
                : (existing != null ? existing.getDurationMs() : 0L);

        long savedPos;
        if (isCompletedPosition(positionMs, effectiveDuration)) {
            savedPos = 0L;
        } else {
            savedPos = positionMs;
        }

        HistoryEntry updated = new HistoryEntry(
                !uriStr.isEmpty() ? uriStr : (existing != null ? existing.getUriString() : ""),
                item.getDisplayName(),
                item.getFileSizeBytes() > 0L
                        ? item.getFileSizeBytes()
                        : (existing != null ? existing.getFileSizeBytes() : 0L),
                item.getMimeType(),
                item.getMediaType(),
                savedPos,
                effectiveDuration,
                System.currentTimeMillis()
        );

        if (idx >= 0) {
            entries.set(idx, updated);
        } else {
            entries.add(0, updated);
        }
        lastPeriodicWriteElapsedMs = SystemClock.elapsedRealtime();
        lastPeriodicWriteKey = buildSignatureKey(uriStr, item.getDisplayName(), item.getFileSizeBytes());
        sortAndTrimLocked();
        persistLocked();
    }

    public synchronized void markCompleted(MediaItem item, long durationMs) {
        if (item == null || item.getMediaType() == MediaType.IMAGE) {
            return;
        }
        String uriStr = item.getVideoUri() != null ? item.getVideoUri().toString() : "";
        int idx = findIndexLocked(uriStr, item.getDisplayName(), item.getFileSizeBytes());
        HistoryEntry existing = idx >= 0 ? entries.get(idx) : null;
        long effectiveDuration = durationMs > 0L
                ? durationMs
                : (existing != null ? existing.getDurationMs() : 0L);

        HistoryEntry updated = new HistoryEntry(
                !uriStr.isEmpty() ? uriStr : (existing != null ? existing.getUriString() : ""),
                item.getDisplayName(),
                item.getFileSizeBytes() > 0L
                        ? item.getFileSizeBytes()
                        : (existing != null ? existing.getFileSizeBytes() : 0L),
                item.getMimeType(),
                item.getMediaType(),
                0L,
                effectiveDuration,
                System.currentTimeMillis()
        );
        if (idx >= 0) {
            entries.set(idx, updated);
        } else {
            entries.add(0, updated);
        }
        sortAndTrimLocked();
        persistLocked();
    }

    public synchronized void clearResume(MediaItem item) {
        if (item == null) {
            return;
        }
        String uriStr = item.getVideoUri() != null ? item.getVideoUri().toString() : "";
        int idx = findIndexLocked(uriStr, item.getDisplayName(), item.getFileSizeBytes());
        if (idx < 0) {
            return;
        }
        HistoryEntry existing = entries.get(idx);
        HistoryEntry cleared = new HistoryEntry(
                existing.getUriString(),
                existing.getDisplayName(),
                existing.getFileSizeBytes(),
                existing.getMimeType(),
                existing.getMediaType(),
                0L,
                existing.getDurationMs(),
                existing.getLastPlayedEpochMs()
        );
        entries.set(idx, cleared);
        persistLocked();
    }

    public synchronized void removeRecent(String uriString) {
        if (uriString == null || uriString.isEmpty()) {
            return;
        }
        boolean removed = false;
        for (int i = entries.size() - 1; i >= 0; i--) {
            if (uriString.equals(entries.get(i).getUriString())) {
                entries.remove(i);
                removed = true;
            }
        }
        if (removed) {
            persistLocked();
        }
    }

    private static boolean isCompletedPosition(long positionMs, long durationMs) {
        if (durationMs <= 0L) {
            return false;
        }
        return positionMs >= (durationMs - NEAR_END_MS)
                || ((positionMs * 100L) / durationMs) >= 97L;
    }

    private int findIndexLocked(String uriString, String displayName, long fileSizeBytes) {
        if (uriString != null && !uriString.isEmpty()) {
            for (int i = 0; i < entries.size(); i++) {
                if (uriString.equals(entries.get(i).getUriString())) {
                    return i;
                }
            }
        }
        String targetSig = buildNameSizeKey(displayName, fileSizeBytes);
        if (targetSig != null) {
            for (int i = 0; i < entries.size(); i++) {
                HistoryEntry candidate = entries.get(i);
                String candidateSig = buildNameSizeKey(
                        candidate.getDisplayName(), candidate.getFileSizeBytes());
                if (targetSig.equals(candidateSig)) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static String buildNameSizeKey(String displayName, long fileSizeBytes) {
        if (displayName == null || displayName.trim().isEmpty()) {
            return null;
        }
        if (fileSizeBytes <= 0L) {
            return null;
        }
        return displayName.trim() + "|" + fileSizeBytes;
    }

    private static String buildSignatureKey(String uriString, String displayName, long fileSizeBytes) {
        String nameSize = buildNameSizeKey(displayName, fileSizeBytes);
        if (nameSize != null) {
            return nameSize;
        }
        return uriString != null ? uriString : "";
    }

    private void sortAndTrimLocked() {
        entries.sort(BY_RECENT_DESC);
        while (entries.size() > MAX_RECORDS) {
            entries.remove(entries.size() - 1);
        }
    }

    private void loadFromPrefsLocked() {
        entries.clear();
        String raw = prefs.getString(KEY_HISTORY_JSON, "[]");
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject obj = arr.optJSONObject(i);
                HistoryEntry entry = HistoryEntry.fromJson(obj);
                if (entry != null && entry.getMediaType() != MediaType.IMAGE) {
                    entries.add(entry);
                }
            }
            sortAndTrimLocked();
        } catch (JSONException ignored) {
            entries.clear();
        }
    }

    private void persistLocked() {
        JSONArray arr = new JSONArray();
        for (HistoryEntry entry : entries) {
            try {
                arr.put(entry.toJson());
            } catch (JSONException ignored) {
            }
        }
        SharedPreferences.Editor editor = prefs.edit().putString(KEY_HISTORY_JSON, arr.toString());
        if (Looper.getMainLooper().isCurrentThread()) {
            editor.apply();
        } else {
            editor.commit();
        }
    }
}
