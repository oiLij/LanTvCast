package com.oilij.lantvcast.util;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import com.oilij.lantvcast.model.MediaItem;

import java.io.File;
import java.util.Locale;

public final class MediaUriHelper {

    private MediaUriHelper() {
    }

    public static MediaItem resolveMediaItem(Context context, Uri uri) {
        if (context == null || uri == null) {
            return null;
        }
        ContentResolver resolver = context.getContentResolver();
        try {
            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (SecurityException ignored) {
            // Transient ACTION_SEND / ACTION_VIEW URIs may not support persistable permissions.
        }

        String displayName = null;
        long sizeBytes = -1L;

        if ("file".equalsIgnoreCase(uri.getScheme()) && uri.getPath() != null) {
            File file = new File(uri.getPath());
            if (file.exists()) {
                displayName = file.getName();
                sizeBytes = file.length();
            }
        } else {
            try (Cursor cursor = resolver.query(
                    uri,
                    new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE},
                    null,
                    null,
                    null)) {
                if (cursor != null && cursor.moveToFirst()) {
                    int nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                    if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                        displayName = cursor.getString(nameIdx);
                    }
                    int sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE);
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                        sizeBytes = cursor.getLong(sizeIdx);
                    }
                }
            } catch (Exception ignored) {
            }

            if (sizeBytes <= 0L) {
                try (ParcelFileDescriptor pfd = resolver.openFileDescriptor(uri, "r")) {
                    if (pfd != null) {
                        long statSize = pfd.getStatSize();
                        if (statSize > 0L) {
                            sizeBytes = statSize;
                        }
                    }
                } catch (Exception ignored) {
                }
            }
        }

        if (displayName == null || displayName.trim().isEmpty()) {
            String lastSegment = uri.getLastPathSegment();
            displayName = (lastSegment != null && !lastSegment.trim().isEmpty())
                    ? lastSegment
                    : "movie.mp4";
        }

        String detectedMime = null;
        try {
            detectedMime = resolver.getType(uri);
        } catch (Exception ignored) {
        }

        return MediaItem.create(uri, displayName, Math.max(0L, sizeBytes), detectedMime);
    }

    public static String formatFileSize(long bytes) {
        if (bytes <= 0L) {
            return "Unknown size";
        }
        double kb = bytes / 1024.0;
        double mb = kb / 1024.0;
        double gb = mb / 1024.0;
        if (gb >= 1.0) {
            return String.format(Locale.US, "%.2f GB", gb);
        } else if (mb >= 1.0) {
            return String.format(Locale.US, "%.1f MB", mb);
        } else if (kb >= 1.0) {
            return String.format(Locale.US, "%.0f KB", kb);
        }
        return bytes + " B";
    }

    public static String formatDuration(long ms) {
        long totalSec = Math.max(0L, ms / 1000L);
        long hours = totalSec / 3600L;
        long minutes = (totalSec % 3600L) / 60L;
        long seconds = totalSec % 60L;
        return String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds);
    }
}
