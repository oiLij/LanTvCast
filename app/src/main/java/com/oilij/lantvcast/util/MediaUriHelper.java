package com.oilij.lantvcast.util;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;

import com.oilij.lantvcast.model.MediaItem;
import com.oilij.lantvcast.model.MediaType;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MediaUriHelper {

    public interface FolderScanCallback {
        void onScanComplete(List<MediaItem> items);

        void onScanError(String message);
    }

    private static final int MAX_SAF_SCAN_DEPTH = 3;
    private static final int MAX_LOCAL_SCAN_DEPTH = 4;
    private static final int MAX_LOCAL_SCAN_FILES = 500;

    private static final ExecutorService SCAN_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "LanTvCast-FolderScan");
        t.setDaemon(true);
        return t;
    });
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());

    public static final Comparator<MediaItem> NATURAL_NAME_COMPARATOR = (a, b) -> {
        String nameA = a != null ? a.getDisplayName() : "";
        String nameB = b != null ? b.getDisplayName() : "";
        return compareNaturalStrings(nameA, nameB);
    };

    private MediaUriHelper() {
    }

    public static MediaItem fromFile(File file) {
        if (file == null || !file.exists() || !file.isFile()) {
            return null;
        }
        String name = file.getName();
        String mime = MediaItem.resolveMimeType(name, null);
        return MediaItem.create(Uri.fromFile(file), name, Math.max(0L, file.length()), mime);
    }

    public static List<MediaItem> resolveFilePaths(List<String> filePaths) {
        if (filePaths == null || filePaths.isEmpty()) {
            return Collections.emptyList();
        }
        List<MediaItem> items = new ArrayList<>(filePaths.size());
        for (String path : filePaths) {
            if (path == null || path.trim().isEmpty()) {
                continue;
            }
            MediaItem item = fromFile(new File(path));
            if (item != null) {
                items.add(item);
            }
        }
        return items;
    }

    public static MediaItem resolveMediaItem(Context context, Uri uri) {
        if (context == null || uri == null) {
            return null;
        }
        if ("file".equalsIgnoreCase(uri.getScheme()) && uri.getPath() != null) {
            File file = new File(uri.getPath());
            if (file.exists() && file.isFile()) {
                return fromFile(file);
            }
        }

        ContentResolver resolver = context.getContentResolver();
        takePersistableReadPermission(resolver, uri);

        String displayName = null;
        long sizeBytes = -1L;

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

        if (displayName == null || displayName.trim().isEmpty()) {
            String lastSegment = uri.getLastPathSegment();
            displayName = (lastSegment != null && !lastSegment.trim().isEmpty())
                    ? lastSegment
                    : "media.mp4";
        }

        String detectedMime = null;
        try {
            detectedMime = resolver.getType(uri);
        } catch (Exception ignored) {
        }

        return MediaItem.create(uri, displayName, Math.max(0L, sizeBytes), detectedMime);
    }

    public static List<MediaItem> resolveMultipleUris(Context context, List<Uri> uris) {
        if (context == null || uris == null || uris.isEmpty()) {
            return Collections.emptyList();
        }
        ContentResolver resolver = context.getContentResolver();
        List<MediaItem> result = new ArrayList<>(uris.size());
        for (Uri uri : uris) {
            if (uri == null) {
                continue;
            }
            if (!"file".equalsIgnoreCase(uri.getScheme())) {
                takePersistableReadPermission(resolver, uri);
            }
            MediaItem item = resolveMediaItem(context, uri);
            if (item != null) {
                result.add(item);
            }
        }
        return result;
    }

    public static void scanLocalFolderAsync(
            File rootDir,
            MediaType filterOrNull,
            FolderScanCallback callback) {
        if (rootDir == null || !rootDir.exists() || !rootDir.isDirectory()) {
            if (callback != null) {
                MAIN_HANDLER.post(() -> callback.onScanError("Folder is unavailable"));
            }
            return;
        }
        SCAN_EXECUTOR.execute(() -> {
            try {
                List<MediaItem> found = scanLocalFolder(rootDir, filterOrNull);
                if (callback != null) {
                    MAIN_HANDLER.post(() -> callback.onScanComplete(found));
                }
            } catch (Exception ex) {
                if (callback != null) {
                    String msg = ex.getMessage() != null ? ex.getMessage() : "Unable to scan folder";
                    MAIN_HANDLER.post(() -> callback.onScanError(msg));
                }
            }
        });
    }

    public static List<MediaItem> scanLocalFolder(File rootDir, MediaType filterOrNull) {
        if (rootDir == null || !rootDir.exists() || !rootDir.isDirectory()) {
            return Collections.emptyList();
        }
        List<MediaItem> items = new ArrayList<>();
        Set<String> visitedDirs = new HashSet<>();
        scanLocalRecursive(rootDir, 0, filterOrNull, visitedDirs, items);
        items.sort(NATURAL_NAME_COMPARATOR);
        return items;
    }

    private static void scanLocalRecursive(
            File dir,
            int depth,
            MediaType filterOrNull,
            Set<String> visitedDirs,
            List<MediaItem> outItems) {
        if (depth > MAX_LOCAL_SCAN_DEPTH || outItems.size() >= MAX_LOCAL_SCAN_FILES) {
            return;
        }
        if (depth > 0 && shouldSkipLocalDirectory(dir)) {
            return;
        }
        String dirKey;
        try {
            dirKey = dir.getCanonicalPath();
        } catch (IOException ex) {
            dirKey = dir.getAbsolutePath();
        }
        if (!visitedDirs.add(dirKey)) {
            return;
        }

        File[] children = dir.listFiles();
        if (children == null || children.length == 0) {
            return;
        }
        Arrays.sort(children, (f1, f2) -> compareNaturalStrings(f1.getName(), f2.getName()));

        List<File> subDirs = new ArrayList<>();
        for (File child : children) {
            if (outItems.size() >= MAX_LOCAL_SCAN_FILES) {
                break;
            }
            String name = child.getName();
            if (name.isEmpty() || name.startsWith(".")) {
                continue;
            }
            if (child.isDirectory()) {
                if (depth < MAX_LOCAL_SCAN_DEPTH && !shouldSkipLocalDirectory(child)) {
                    subDirs.add(child);
                }
            } else if (child.isFile() && child.canRead()) {
                if (MediaItem.isSupportedMediaFile(name, null)) {
                    MediaItem item = fromFile(child);
                    if (item != null && (filterOrNull == null || item.getMediaType() == filterOrNull)) {
                        outItems.add(item);
                    }
                }
            }
        }

        for (File subDir : subDirs) {
            if (outItems.size() >= MAX_LOCAL_SCAN_FILES) {
                break;
            }
            scanLocalRecursive(subDir, depth + 1, filterOrNull, visitedDirs, outItems);
        }
    }

    public static boolean shouldSkipLocalDirectory(File dir) {
        if (dir == null) {
            return true;
        }
        String name = dir.getName();
        if (name.isEmpty() || name.startsWith(".")) {
            return true;
        }
        String lowerName = name.toLowerCase(Locale.US);
        if ("thumbnails".equals(lowerName) || ".thumbnails".equals(lowerName)) {
            return true;
        }
        File parent = dir.getParentFile();
        if (parent != null && "android".equalsIgnoreCase(parent.getName())) {
            if ("data".equals(lowerName) || "obb".equals(lowerName)) {
                return true;
            }
        }
        String pathLower = dir.getAbsolutePath().toLowerCase(Locale.US);
        return pathLower.endsWith("/android/data") || pathLower.endsWith("/android/obb");
    }

    public static void scanMediaFolderAsync(Context context, Uri treeUri, FolderScanCallback callback) {
        if (context == null || treeUri == null) {
            if (callback != null) {
                MAIN_HANDLER.post(() -> callback.onScanError("Invalid folder"));
            }
            return;
        }
        final Context appContext = context.getApplicationContext();
        SCAN_EXECUTOR.execute(() -> {
            try {
                List<MediaItem> found = scanMediaFolder(appContext, treeUri);
                if (callback != null) {
                    MAIN_HANDLER.post(() -> callback.onScanComplete(found));
                }
            } catch (Exception ex) {
                if (callback != null) {
                    String msg = ex.getMessage() != null ? ex.getMessage() : "Unable to scan folder";
                    MAIN_HANDLER.post(() -> callback.onScanError(msg));
                }
            }
        });
    }

    /**
     * Scans a SAF folder tree URI for video, audio, and image files up to depth 3 and returns them naturally sorted.
     * Must be called from a background thread.
     */
    public static List<MediaItem> scanMediaFolder(Context context, Uri treeUri) {
        if (context == null || treeUri == null) {
            return Collections.emptyList();
        }
        ContentResolver resolver = context.getContentResolver();
        takePersistableReadPermission(resolver, treeUri);

        String rootDocId;
        try {
            rootDocId = DocumentsContract.getTreeDocumentId(treeUri);
        } catch (Exception ex) {
            return Collections.emptyList();
        }
        if (rootDocId == null || rootDocId.isEmpty()) {
            return Collections.emptyList();
        }

        List<MediaItem> items = new ArrayList<>();
        Set<String> visitedDirs = new HashSet<>();
        scanFolderRecursive(resolver, treeUri, rootDocId, 0, visitedDirs, items);
        items.sort(NATURAL_NAME_COMPARATOR);
        return items;
    }

    private static void scanFolderRecursive(
            ContentResolver resolver,
            Uri treeUri,
            String parentDocId,
            int depth,
            Set<String> visitedDirs,
            List<MediaItem> outItems) {
        if (depth > MAX_SAF_SCAN_DEPTH || !visitedDirs.add(parentDocId)) {
            return;
        }
        Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId);
        String[] projection = new String[]{
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE
        };
        List<String> subDirIds = new ArrayList<>();
        try (Cursor cursor = resolver.query(childrenUri, projection, null, null, null)) {
            if (cursor == null) {
                return;
            }
            int idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID);
            int nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME);
            int mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE);
            int sizeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE);

            while (cursor.moveToNext()) {
                String docId = idIdx >= 0 && !cursor.isNull(idIdx) ? cursor.getString(idIdx) : null;
                if (docId == null || docId.isEmpty()) {
                    continue;
                }
                String name = nameIdx >= 0 && !cursor.isNull(nameIdx) ? cursor.getString(nameIdx) : "";
                String mime = mimeIdx >= 0 && !cursor.isNull(mimeIdx) ? cursor.getString(mimeIdx) : "";
                long size = sizeIdx >= 0 && !cursor.isNull(sizeIdx) ? cursor.getLong(sizeIdx) : 0L;

                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                    if (depth < MAX_SAF_SCAN_DEPTH) {
                        subDirIds.add(docId);
                    }
                } else if (MediaItem.isSupportedMediaFile(name, mime)) {
                    Uri docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId);
                    MediaItem item = MediaItem.create(docUri, name, Math.max(0L, size), mime);
                    outItems.add(item);
                }
            }
        } catch (Exception ignored) {
        }

        for (String subDirId : subDirIds) {
            scanFolderRecursive(resolver, treeUri, subDirId, depth + 1, visitedDirs, outItems);
        }
    }

    public static boolean canReadUri(Context context, Uri uri) {
        if (context == null || uri == null) {
            return false;
        }
        if ("file".equalsIgnoreCase(uri.getScheme()) && uri.getPath() != null) {
            File file = new File(uri.getPath());
            return file.exists() && file.isFile() && file.canRead();
        }
        ContentResolver resolver = context.getContentResolver();
        try (ParcelFileDescriptor pfd = resolver.openFileDescriptor(uri, "r")) {
            if (pfd != null) {
                return true;
            }
        } catch (Exception ignored) {
        }
        try (InputStream is = resolver.openInputStream(uri)) {
            return is != null;
        } catch (Exception ignored) {
            return false;
        }
    }

    private static void takePersistableReadPermission(ContentResolver resolver, Uri uri) {
        try {
            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Exception ignored) {
            // Transient ACTION_SEND / ACTION_VIEW or non-persistable URIs are expected to throw.
        }
    }

    public static int compareNaturalStrings(String a, String b) {
        String s1 = a != null ? a : "";
        String s2 = b != null ? b : "";
        int i = 0;
        int j = 0;
        int len1 = s1.length();
        int len2 = s2.length();

        while (i < len1 && j < len2) {
            char c1 = s1.charAt(i);
            char c2 = s2.charAt(j);
            boolean d1 = Character.isDigit(c1);
            boolean d2 = Character.isDigit(c2);

            if (d1 && d2) {
                int start1 = i;
                while (i < len1 && Character.isDigit(s1.charAt(i))) i++;
                int start2 = j;
                while (j < len2 && Character.isDigit(s2.charAt(j))) j++;

                String num1 = stripLeadingZeros(s1.substring(start1, i));
                String num2 = stripLeadingZeros(s2.substring(start2, j));
                if (num1.length() != num2.length()) {
                    return Integer.compare(num1.length(), num2.length());
                }
                int cmp = num1.compareTo(num2);
                if (cmp != 0) {
                    return cmp;
                }
                int rawLenCmp = Integer.compare(i - start1, j - start2);
                if (rawLenCmp != 0) {
                    return rawLenCmp;
                }
            } else {
                char lc1 = Character.toLowerCase(c1);
                char lc2 = Character.toLowerCase(c2);
                if (lc1 != lc2) {
                    return Character.compare(lc1, lc2);
                }
                i++;
                j++;
            }
        }
        return Integer.compare(len1 - i, len2 - j);
    }

    private static String stripLeadingZeros(String digits) {
        int idx = 0;
        while (idx < digits.length() - 1 && digits.charAt(idx) == '0') {
            idx++;
        }
        return digits.substring(idx);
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

    public static String formatCompactDuration(long ms) {
        long totalSec = Math.max(0L, ms / 1000L);
        long hours = totalSec / 3600L;
        long minutes = (totalSec % 3600L) / 60L;
        long seconds = totalSec % 60L;
        if (hours > 0L) {
            return String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds);
        }
        return String.format(Locale.US, "%d:%02d", minutes, seconds);
    }
}
