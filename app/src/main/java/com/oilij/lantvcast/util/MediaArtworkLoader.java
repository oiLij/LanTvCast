package com.oilij.lantvcast.util;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.media.MediaMetadataRetriever;
import android.media.ThumbnailUtils;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.LruCache;
import android.util.Size;

import com.oilij.lantvcast.model.MediaItem;
import com.oilij.lantvcast.model.MediaType;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MediaArtworkLoader {

    public interface ArtworkCallback {
        void onArtworkLoaded(String requestKey, Bitmap bitmap);
    }

    private static final int CACHE_BYTES = 4 * 1024 * 1024;
    private static final int MAX_PHOTO_DIM = 960;
    private static final int MAX_THUMB_DIM = 720;

    private static final LruCache<String, Bitmap> CACHE = new LruCache<String, Bitmap>(CACHE_BYTES) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return value != null ? Math.max(1, value.getAllocationByteCount()) : 1;
        }
    };

    private static final ExecutorService EXECUTOR = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "LanTvCast-Artwork");
        t.setDaemon(true);
        return t;
    });

    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());

    private MediaArtworkLoader() {
    }

    public static String buildRequestKey(MediaItem item) {
        if (item == null) {
            return "";
        }
        String uriStr = item.getVideoUri() != null ? item.getVideoUri().toString() : "";
        return item.getMediaType().name() + "|" + uriStr + "|" + item.getDisplayName();
    }

    public static Bitmap getCached(String requestKey) {
        if (requestKey == null || requestKey.isEmpty()) {
            return null;
        }
        Bitmap bmp = CACHE.get(requestKey);
        return (bmp != null && !bmp.isRecycled()) ? bmp : null;
    }

    public static void loadArtworkAsync(Context context, MediaItem item, ArtworkCallback callback) {
        if (context == null || item == null || item.getVideoUri() == null || callback == null) {
            return;
        }
        final String key = buildRequestKey(item);
        Bitmap cached = getCached(key);
        if (cached != null) {
            callback.onArtworkLoaded(key, cached);
            return;
        }
        final Context appContext = context.getApplicationContext();
        EXECUTOR.execute(() -> {
            Bitmap loaded = null;
            try {
                MediaType type = item.getMediaType();
                if (type == MediaType.IMAGE) {
                    loaded = decodeDownsampledPhoto(appContext, item.getVideoUri(), MAX_PHOTO_DIM, MAX_PHOTO_DIM);
                } else if (type == MediaType.AUDIO) {
                    loaded = decodeAudioEmbeddedArt(appContext, item.getVideoUri(), MAX_THUMB_DIM, MAX_THUMB_DIM);
                } else {
                    loaded = decodeVideoThumbnail(appContext, item.getVideoUri(), MAX_THUMB_DIM, MAX_THUMB_DIM);
                }
            } catch (Throwable ignored) {
                loaded = null;
            }
            if (loaded != null && !loaded.isRecycled()) {
                CACHE.put(key, loaded);
            }
            final Bitmap result = loaded;
            MAIN_HANDLER.post(() -> callback.onArtworkLoaded(key, result));
        });
    }

    private static Bitmap decodeDownsampledPhoto(Context context, Uri uri, int maxW, int maxH) throws IOException {
        int orientation = ExifInterface.ORIENTATION_NORMAL;
        try (InputStream exifIn = openMediaStream(context, uri)) {
            if (exifIn != null) {
                ExifInterface exif = new ExifInterface(exifIn);
                orientation = exif.getAttributeInt(
                        ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL);
            }
        } catch (Exception ignored) {
        }

        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try (InputStream boundsIn = openMediaStream(context, uri)) {
            if (boundsIn != null) {
                BitmapFactory.decodeStream(boundsIn, null, bounds);
            }
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return null;
        }

        BitmapFactory.Options decodeOpts = new BitmapFactory.Options();
        decodeOpts.inSampleSize = computeSampleSize(bounds.outWidth, bounds.outHeight, maxW, maxH);
        decodeOpts.inPreferredConfig = Bitmap.Config.RGB_565;

        Bitmap decoded;
        try (InputStream decodeIn = openMediaStream(context, uri)) {
            decoded = decodeIn != null ? BitmapFactory.decodeStream(decodeIn, null, decodeOpts) : null;
        }
        if (decoded == null) {
            return null;
        }
        Bitmap oriented = applyExifOrientation(decoded, orientation);
        if (oriented != decoded && !decoded.isRecycled()) {
            decoded.recycle();
        }
        return oriented;
    }

    private static Bitmap decodeAudioEmbeddedArt(Context context, Uri uri, int maxW, int maxH) {
        MediaMetadataRetriever mmr = new MediaMetadataRetriever();
        byte[] art = null;
        try {
            setDataSourceSafe(context, mmr, uri);
            art = mmr.getEmbeddedPicture();
        } catch (Exception ignored) {
            art = null;
        } finally {
            try {
                mmr.release();
            } catch (Exception ignored) {
            }
        }
        if (art == null || art.length == 0) {
            return null;
        }
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(art, 0, art.length, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return null;
        }
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = computeSampleSize(bounds.outWidth, bounds.outHeight, maxW, maxH);
        opts.inPreferredConfig = Bitmap.Config.RGB_565;
        return BitmapFactory.decodeByteArray(art, 0, art.length, opts);
    }

    @SuppressWarnings("deprecation")
    private static Bitmap decodeVideoThumbnail(Context context, Uri uri, int maxW, int maxH) {
        MediaMetadataRetriever mmr = new MediaMetadataRetriever();
        Bitmap frame = null;
        try {
            setDataSourceSafe(context, mmr, uri);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                frame = mmr.getScaledFrameAtTime(
                        -1L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, maxW, maxH);
            }
            if (frame == null) {
                frame = mmr.getFrameAtTime(-1L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
            }
        } catch (Exception ignored) {
            frame = null;
        } finally {
            try {
                mmr.release();
            } catch (Exception ignored) {
            }
        }

        if (frame == null && "file".equalsIgnoreCase(uri.getScheme()) && uri.getPath() != null) {
            File file = new File(uri.getPath());
            if (file.exists()) {
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        frame = ThumbnailUtils.createVideoThumbnail(file, new Size(maxW, maxH), null);
                    } else {
                        frame = ThumbnailUtils.createVideoThumbnail(
                                file.getAbsolutePath(), MediaStore.Images.Thumbnails.MINI_KIND);
                    }
                } catch (Exception ignored) {
                    frame = null;
                }
            }
        }

        if (frame == null) {
            return null;
        }
        return downscaleBitmapIfNeeded(frame, maxW, maxH);
    }

    private static void setDataSourceSafe(Context context, MediaMetadataRetriever mmr, Uri uri) {
        if ("file".equalsIgnoreCase(uri.getScheme()) && uri.getPath() != null) {
            mmr.setDataSource(uri.getPath());
        } else {
            mmr.setDataSource(context, uri);
        }
    }

    private static InputStream openMediaStream(Context context, Uri uri) throws IOException {
        if ("file".equalsIgnoreCase(uri.getScheme()) && uri.getPath() != null) {
            return new FileInputStream(new File(uri.getPath()));
        }
        return context.getContentResolver().openInputStream(uri);
    }

    private static int computeSampleSize(int width, int height, int reqWidth, int reqHeight) {
        int inSampleSize = 1;
        if (height > reqHeight || width > reqWidth) {
            int halfHeight = height / 2;
            int halfWidth = width / 2;
            while ((halfHeight / inSampleSize) >= reqHeight && (halfWidth / inSampleSize) >= reqWidth) {
                inSampleSize *= 2;
            }
        }
        return Math.max(1, inSampleSize);
    }

    private static Bitmap downscaleBitmapIfNeeded(Bitmap src, int maxW, int maxH) {
        int w = src.getWidth();
        int h = src.getHeight();
        if (w <= 0 || h <= 0 || (w <= maxW && h <= maxH)) {
            return src;
        }
        float scale = Math.min((float) maxW / (float) w, (float) maxH / (float) h);
        int targetW = Math.max(1, Math.round(w * scale));
        int targetH = Math.max(1, Math.round(h * scale));
        try {
            Bitmap scaled = Bitmap.createScaledBitmap(src, targetW, targetH, true);
            if (scaled != src && !src.isRecycled()) {
                src.recycle();
            }
            return scaled;
        } catch (OutOfMemoryError err) {
            return src;
        }
    }

    private static Bitmap applyExifOrientation(Bitmap source, int orientation) {
        Matrix matrix = new Matrix();
        switch (orientation) {
            case ExifInterface.ORIENTATION_FLIP_HORIZONTAL:
                matrix.setScale(-1f, 1f);
                break;
            case ExifInterface.ORIENTATION_ROTATE_180:
                matrix.setRotate(180f);
                break;
            case ExifInterface.ORIENTATION_FLIP_VERTICAL:
                matrix.setRotate(180f);
                matrix.postScale(-1f, 1f);
                break;
            case ExifInterface.ORIENTATION_TRANSPOSE:
                matrix.setRotate(90f);
                matrix.postScale(-1f, 1f);
                break;
            case ExifInterface.ORIENTATION_ROTATE_90:
                matrix.setRotate(90f);
                break;
            case ExifInterface.ORIENTATION_TRANSVERSE:
                matrix.setRotate(-90f);
                matrix.postScale(-1f, 1f);
                break;
            case ExifInterface.ORIENTATION_ROTATE_270:
                matrix.setRotate(-90f);
                break;
            default:
                return source;
        }
        try {
            return Bitmap.createBitmap(
                    source, 0, 0, source.getWidth(), source.getHeight(), matrix, true);
        } catch (OutOfMemoryError err) {
            return source;
        }
    }
}
