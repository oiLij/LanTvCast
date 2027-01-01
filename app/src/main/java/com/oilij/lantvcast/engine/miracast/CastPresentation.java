package com.oilij.lantvcast.engine.miracast;

import android.app.Presentation;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Matrix;
import android.media.AudioAttributes;
import android.media.ExifInterface;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.Gravity;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.oilij.lantvcast.model.AudioTrackOption;
import com.oilij.lantvcast.model.MediaItem;
import com.oilij.lantvcast.model.MediaType;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class CastPresentation extends Presentation implements SurfaceHolder.Callback {

    public interface PresentationCallback {
        void onPrepared();

        void onPlaybackError(String message);

        void onPlaybackCompleted();
    }

    private static final Map<String, String> ISO_LANGUAGE_FALLBACKS = buildIsoFallbacks();

    private static Map<String, String> buildIsoFallbacks() {
        Map<String, String> map = new HashMap<>();
        map.put("tam", "Tamil");
        map.put("ta", "Tamil");
        map.put("eng", "English");
        map.put("en", "English");
        map.put("hin", "Hindi");
        map.put("hi", "Hindi");
        map.put("tel", "Telugu");
        map.put("te", "Telugu");
        map.put("mal", "Malayalam");
        map.put("ml", "Malayalam");
        map.put("kan", "Kannada");
        map.put("kn", "Kannada");
        map.put("mar", "Marathi");
        map.put("mr", "Marathi");
        map.put("ben", "Bengali");
        map.put("bn", "Bengali");
        map.put("pan", "Punjabi");
        map.put("pa", "Punjabi");
        map.put("guj", "Gujarati");
        map.put("gu", "Gujarati");
        map.put("urd", "Urdu");
        map.put("ur", "Urdu");
        map.put("jpn", "Japanese");
        map.put("ja", "Japanese");
        map.put("kor", "Korean");
        map.put("ko", "Korean");
        map.put("zho", "Chinese");
        map.put("chi", "Chinese");
        map.put("zh", "Chinese");
        map.put("spa", "Spanish");
        map.put("es", "Spanish");
        map.put("fra", "French");
        map.put("fre", "French");
        map.put("fr", "French");
        map.put("deu", "German");
        map.put("ger", "German");
        map.put("de", "German");
        map.put("rus", "Russian");
        map.put("ru", "Russian");
        map.put("ara", "Arabic");
        map.put("ar", "Arabic");
        return Collections.unmodifiableMap(map);
    }

    private final MediaItem mediaItem;
    private final Uri mediaUri;
    private final MediaType mediaType;
    private final PresentationCallback callback;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService imageExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "LanTvCast-MiracastImg");
        t.setDaemon(true);
        return t;
    });

    private FrameLayout rootLayout;
    private SurfaceView surfaceView;
    private ImageView imageView;
    private LinearLayout audioPanel;
    private TextView tvAudioTitle;
    private MediaPlayer mediaPlayer;
    private Bitmap currentBitmap;
    private volatile boolean released = false;
    private boolean surfaceReady = false;
    private boolean prepared = false;
    private long pendingSeekMs = -1L;

    private List<AudioTrackOption> audioTracks = Collections.emptyList();
    private int selectedAudioTrackIndex = -1;
    private float playbackSpeed = 1.0f;
    private boolean fillScreen = false;
    private int photoRotationDegrees = 0;

    public CastPresentation(
            Context displayContext,
            Display display,
            Uri videoUri,
            PresentationCallback callback) {
        this(displayContext, display, MediaItem.create(videoUri, "Video", 0L, "video/mp4"), 0L, callback);
    }

    public CastPresentation(
            Context displayContext,
            Display display,
            Uri videoUri,
            long startPositionMs,
            PresentationCallback callback) {
        this(displayContext, display, MediaItem.create(videoUri, "Video", 0L, "video/mp4"), startPositionMs, callback);
    }

    public CastPresentation(
            Context displayContext,
            Display display,
            MediaItem mediaItem,
            long startPositionMs,
            PresentationCallback callback) {
        super(displayContext, display);
        this.mediaItem = mediaItem;
        this.mediaUri = mediaItem != null ? mediaItem.getVideoUri() : null;
        this.mediaType = mediaItem != null ? mediaItem.getMediaType() : MediaType.VIDEO;
        this.callback = callback;
        this.pendingSeekMs = (this.mediaType != MediaType.IMAGE && startPositionMs >= 5_000L)
                ? startPositionMs
                : -1L;
        configureOverlayWindow();
    }

    private void configureOverlayWindow() {
        Window window = getWindow();
        if (window == null) {
            return;
        }
        int windowType = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_SYSTEM_ALERT;
        window.setType(windowType);
        window.addFlags(
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                        | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        rootLayout = new FrameLayout(getContext());
        rootLayout.setBackgroundColor(Color.BLACK);
        rootLayout.setClipChildren(true);
        rootLayout.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        surfaceView = new SurfaceView(getContext());
        surfaceView.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.CENTER));
        surfaceView.getHolder().addCallback(this);
        rootLayout.addView(surfaceView);

        imageView = new ImageView(getContext());
        imageView.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.CENTER));
        imageView.setBackgroundColor(Color.BLACK);
        imageView.setScaleType(fillScreen ? ImageView.ScaleType.CENTER_CROP : ImageView.ScaleType.FIT_CENTER);
        imageView.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            if (mediaType == MediaType.IMAGE && currentBitmap != null && !currentBitmap.isRecycled()) {
                applyImageMatrix();
            }
        });
        rootLayout.addView(imageView);

        audioPanel = buildAudioPanel();
        rootLayout.addView(audioPanel);

        setContentView(rootLayout);

        if (mediaType == MediaType.IMAGE) {
            surfaceView.setVisibility(View.GONE);
            audioPanel.setVisibility(View.GONE);
            imageView.setVisibility(View.VISIBLE);
            loadImageAsync();
        } else if (mediaType == MediaType.AUDIO) {
            surfaceView.setVisibility(View.GONE);
            imageView.setVisibility(View.GONE);
            audioPanel.setVisibility(View.VISIBLE);
            if (tvAudioTitle != null && mediaItem != null) {
                tvAudioTitle.setText(mediaItem.getDisplayName());
            }
            initAndPrepareMediaPlayer(null);
        } else {
            imageView.setVisibility(View.GONE);
            audioPanel.setVisibility(View.GONE);
            surfaceView.setVisibility(View.VISIBLE);
        }
    }

    private LinearLayout buildAudioPanel() {
        LinearLayout panel = new LinearLayout(getContext());
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setGravity(Gravity.CENTER);
        panel.setBackgroundColor(Color.parseColor("#0B0E14"));
        int pad = Math.round(40 * getContext().getResources().getDisplayMetrics().density);
        panel.setPadding(pad, pad, pad, pad);
        panel.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        TextView badge = new TextView(getContext());
        badge.setText("NOW PLAYING AUDIO");
        badge.setTextColor(Color.parseColor("#8AB4F8"));
        badge.setTextSize(14f);
        badge.setGravity(Gravity.CENTER);
        panel.addView(badge);

        tvAudioTitle = new TextView(getContext());
        tvAudioTitle.setText(mediaItem != null ? mediaItem.getDisplayName() : "Audio");
        tvAudioTitle.setTextColor(Color.parseColor("#F1F3F4"));
        tvAudioTitle.setTextSize(26f);
        tvAudioTitle.setGravity(Gravity.CENTER);
        tvAudioTitle.setMaxLines(3);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        titleLp.topMargin = Math.round(14 * getContext().getResources().getDisplayMetrics().density);
        tvAudioTitle.setLayoutParams(titleLp);
        panel.addView(tvAudioTitle);

        TextView sub = new TextView(getContext());
        sub.setText("Audio");
        sub.setTextColor(Color.parseColor("#BDC1C6"));
        sub.setTextSize(16f);
        sub.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = Math.round(10 * getContext().getResources().getDisplayMetrics().density);
        sub.setLayoutParams(subLp);
        panel.addView(sub);

        return panel;
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        surfaceReady = true;
        if (mediaType == MediaType.VIDEO) {
            initAndPrepareMediaPlayer(holder);
        }
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        if (mediaType == MediaType.VIDEO && mediaPlayer != null && prepared) {
            updateAspectRatio(mediaPlayer.getVideoWidth(), mediaPlayer.getVideoHeight());
        }
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        surfaceReady = false;
        if (mediaType == MediaType.VIDEO) {
            releaseMediaPlayer();
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        releaseResources();
    }

    private void loadImageAsync() {
        if (mediaUri == null) {
            if (callback != null) {
                callback.onPlaybackError("Invalid image URI");
            }
            return;
        }
        final int[] targetSize = resolveTargetDisplaySize();
        final int maxW = targetSize[0];
        final int maxH = targetSize[1];

        imageExecutor.execute(() -> {
            if (released) {
                return;
            }
            try {
                int orientation = ExifInterface.ORIENTATION_NORMAL;
                try (InputStream exifIn = openMediaInputStream(mediaUri)) {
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
                try (InputStream boundsIn = openMediaInputStream(mediaUri)) {
                    if (boundsIn != null) {
                        BitmapFactory.decodeStream(boundsIn, null, bounds);
                    }
                }
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                    throw new IOException("Unable to decode image bounds");
                }

                int inSampleSize = computePowerOfTwoSampleSize(bounds.outWidth, bounds.outHeight, maxW, maxH);
                BitmapFactory.Options decodeOpts = new BitmapFactory.Options();
                decodeOpts.inSampleSize = inSampleSize;

                Bitmap decoded;
                try (InputStream decodeIn = openMediaInputStream(mediaUri)) {
                    decoded = decodeIn != null ? BitmapFactory.decodeStream(decodeIn, null, decodeOpts) : null;
                }
                if (decoded == null) {
                    throw new IOException("Unable to decode image");
                }

                Bitmap finalBitmap = applyExifOrientation(decoded, orientation);
                if (finalBitmap != decoded && !decoded.isRecycled()) {
                    decoded.recycle();
                }

                mainHandler.post(() -> {
                    if (released || imageView == null) {
                        if (finalBitmap != null && !finalBitmap.isRecycled()) {
                            finalBitmap.recycle();
                        }
                        return;
                    }
                    Bitmap previous = currentBitmap;
                    currentBitmap = finalBitmap;
                    imageView.setImageBitmap(finalBitmap);
                    applyImageMatrix();
                    if (previous != null && previous != finalBitmap && !previous.isRecycled()) {
                        previous.recycle();
                    }
                    if (callback != null) {
                        callback.onPrepared();
                    }
                });
            } catch (Exception ex) {
                if (!released && callback != null) {
                    String msg = ex.getMessage() != null ? ex.getMessage() : "Unable to display photo";
                    mainHandler.post(() -> callback.onPlaybackError(msg));
                }
            }
        });
    }

    private InputStream openMediaInputStream(Uri uri) throws IOException {
        if ("file".equalsIgnoreCase(uri.getScheme()) && uri.getPath() != null) {
            return new FileInputStream(new File(uri.getPath()));
        }
        return getContext().getContentResolver().openInputStream(uri);
    }

    private int[] resolveTargetDisplaySize() {
        Display display = getDisplay();
        if (display != null) {
            Display.Mode mode = display.getMode();
            if (mode != null && mode.getPhysicalWidth() > 0 && mode.getPhysicalHeight() > 0) {
                return new int[]{mode.getPhysicalWidth(), mode.getPhysicalHeight()};
            }
        }
        DisplayMetrics dm = getContext().getResources().getDisplayMetrics();
        int w = dm.widthPixels > 0 ? dm.widthPixels : 1920;
        int h = dm.heightPixels > 0 ? dm.heightPixels : 1080;
        return new int[]{w, h};
    }

    private static int computePowerOfTwoSampleSize(int width, int height, int reqWidth, int reqHeight) {
        int inSampleSize = 1;
        if (height > reqHeight || width > reqWidth) {
            int halfHeight = height / 2;
            int halfWidth = width / 2;
            while ((halfHeight / inSampleSize) >= reqHeight && (halfWidth / inSampleSize) >= reqWidth) {
                inSampleSize *= 2;
            }
        }
        while ((width / inSampleSize) > 4096 || (height / inSampleSize) > 4096) {
            inSampleSize *= 2;
        }
        return Math.max(1, inSampleSize);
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

    private void initAndPrepareMediaPlayer(SurfaceHolder holder) {
        releaseMediaPlayer();
        if (mediaUri == null || mediaType == MediaType.IMAGE) {
            return;
        }
        if (mediaType == MediaType.VIDEO && (!surfaceReady || holder == null)) {
            return;
        }

        MediaPlayer mp = new MediaPlayer();
        this.mediaPlayer = mp;
        this.prepared = false;

        try {
            int contentType = mediaType == MediaType.AUDIO
                    ? AudioAttributes.CONTENT_TYPE_MUSIC
                    : AudioAttributes.CONTENT_TYPE_MOVIE;
            mp.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(contentType)
                    .build());
            mp.setDataSource(getContext(), mediaUri);
            if (mediaType == MediaType.VIDEO && holder != null) {
                mp.setDisplay(holder);
            }
            mp.setScreenOnWhilePlaying(true);

            if (mediaType == MediaType.VIDEO) {
                mp.setOnVideoSizeChangedListener((player, videoWidth, videoHeight) ->
                        updateAspectRatio(videoWidth, videoHeight));
            }

            mp.setOnPreparedListener(player -> {
                prepared = true;
                if (mediaType == MediaType.VIDEO) {
                    updateAspectRatio(player.getVideoWidth(), player.getVideoHeight());
                    detectAudioTracks(player);
                } else {
                    audioTracks = Collections.emptyList();
                    selectedAudioTrackIndex = -1;
                }
                if (pendingSeekMs >= 0L) {
                    seekPlayer(pendingSeekMs);
                    pendingSeekMs = -1L;
                }
                player.start();
                if (Math.abs(playbackSpeed - 1.0f) > 0.01f) {
                    setPlaybackSpeed(playbackSpeed);
                }
                if (callback != null) {
                    callback.onPrepared();
                }
            });

            mp.setOnCompletionListener(player -> {
                if (callback != null) {
                    callback.onPlaybackCompleted();
                }
            });

            mp.setOnErrorListener((player, what, extra) -> {
                prepared = false;
                if (callback != null) {
                    callback.onPlaybackError(
                            "Phone player could not decode this file (err " + what + "/" + extra + ")");
                }
                return true;
            });

            mp.prepareAsync();
        } catch (Exception ex) {
            releaseMediaPlayer();
            if (callback != null) {
                callback.onPlaybackError(ex.getMessage() != null ? ex.getMessage() : "Unable to play media");
            }
        }
    }

    private void detectAudioTracks(MediaPlayer player) {
        List<AudioTrackOption> detected = new ArrayList<>();
        int selected = -1;
        try {
            MediaPlayer.TrackInfo[] trackInfos = player.getTrackInfo();
            if (trackInfos != null) {
                int audioOrdinal = 0;
                for (int i = 0; i < trackInfos.length; i++) {
                    MediaPlayer.TrackInfo info = trackInfos[i];
                    if (info != null
                            && info.getTrackType() == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO) {
                        audioOrdinal++;
                        String label = buildAudioTrackLabel(audioOrdinal, info.getLanguage());
                        detected.add(new AudioTrackOption(i, label));
                    }
                }
            }
        } catch (Exception ignored) {
        }

        try {
            selected = player.getSelectedTrack(MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO);
        } catch (Exception ignored) {
            selected = -1;
        }
        if (selected < 0 && !detected.isEmpty()) {
            selected = detected.get(0).getTrackIndex();
        }

        this.audioTracks = detected.isEmpty()
                ? Collections.emptyList()
                : Collections.unmodifiableList(detected);
        this.selectedAudioTrackIndex = selected;
    }

    private static String buildAudioTrackLabel(int audioNumber, String rawLanguage) {
        if (rawLanguage == null) {
            return "Audio Track " + audioNumber;
        }
        String code = rawLanguage.trim();
        if (code.isEmpty() || "und".equalsIgnoreCase(code)) {
            return "Audio Track " + audioNumber;
        }
        String lower = code.toLowerCase(Locale.US);
        String mapped = ISO_LANGUAGE_FALLBACKS.get(lower);
        if (mapped != null) {
            return "Track " + audioNumber + " · " + mapped;
        }

        String display = Locale.forLanguageTag(code).getDisplayLanguage(Locale.getDefault());
        if (display == null || display.trim().isEmpty() || display.equalsIgnoreCase(code)) {
            display = new Locale(lower).getDisplayLanguage(Locale.getDefault());
        }
        if (display != null && !display.trim().isEmpty() && !display.equalsIgnoreCase(code)) {
            String trimmed = display.trim();
            if (trimmed.length() > 1) {
                trimmed = trimmed.substring(0, 1).toUpperCase(Locale.getDefault()) + trimmed.substring(1);
            }
            return "Track " + audioNumber + " · " + trimmed;
        }
        return "Track " + audioNumber + " · " + code.toUpperCase(Locale.US);
    }

    private void updateAspectRatio(int videoWidth, int videoHeight) {
        if (surfaceView == null || rootLayout == null || videoWidth <= 0 || videoHeight <= 0) {
            return;
        }
        int containerW = rootLayout.getWidth();
        int containerH = rootLayout.getHeight();
        if (containerW <= 0 || containerH <= 0) {
            DisplayMetrics dm = getContext().getResources().getDisplayMetrics();
            containerW = dm.widthPixels;
            containerH = dm.heightPixels;
        }
        if (containerW <= 0 || containerH <= 0) {
            return;
        }

        double scaleX = (double) containerW / (double) videoWidth;
        double scaleY = (double) containerH / (double) videoHeight;
        double scale = fillScreen ? Math.max(scaleX, scaleY) : Math.min(scaleX, scaleY);

        int targetW = Math.max(1, (int) Math.round(videoWidth * scale));
        int targetH = Math.max(1, (int) Math.round(videoHeight * scale));

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(targetW, targetH, Gravity.CENTER);
        surfaceView.setLayoutParams(lp);
    }

    public void playMedia() {
        MediaPlayer mp = this.mediaPlayer;
        if (mp != null && prepared) {
            try {
                if (!mp.isPlaying()) {
                    mp.start();
                }
            } catch (IllegalStateException ignored) {
            }
        }
    }

    public void pauseMedia() {
        MediaPlayer mp = this.mediaPlayer;
        if (mp != null && prepared) {
            try {
                if (mp.isPlaying()) {
                    mp.pause();
                }
            } catch (IllegalStateException ignored) {
            }
        }
    }

    public void seekToMedia(long positionMs) {
        if (mediaType == MediaType.IMAGE) {
            return;
        }
        long clamped = Math.max(0L, positionMs);
        if (mediaPlayer != null && prepared) {
            seekPlayer(clamped);
        } else {
            pendingSeekMs = clamped;
        }
    }

    private void seekPlayer(long positionMs) {
        MediaPlayer mp = this.mediaPlayer;
        if (mp == null || !prepared) return;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                mp.seekTo(positionMs, MediaPlayer.SEEK_CLOSEST);
            } else {
                mp.seekTo((int) Math.min(Integer.MAX_VALUE, positionMs));
            }
        } catch (IllegalStateException ignored) {
        }
    }

    public void selectAudioTrack(int trackIndex) {
        MediaPlayer mp = this.mediaPlayer;
        if (mp != null && prepared && trackIndex >= 0) {
            try {
                mp.selectTrack(trackIndex);
                this.selectedAudioTrackIndex = trackIndex;
            } catch (Exception ignored) {
            }
        }
    }

    public void setPlaybackSpeed(float speed) {
        if (mediaType == MediaType.IMAGE) {
            return;
        }
        float clamped = Math.max(0.5f, Math.min(2.0f, speed));
        this.playbackSpeed = clamped;
        MediaPlayer mp = this.mediaPlayer;
        if (mp != null && prepared) {
            try {
                boolean wasPlaying = mp.isPlaying();
                PlaybackParams params = mp.getPlaybackParams();
                params.setSpeed(clamped);
                mp.setPlaybackParams(params);
                if (!wasPlaying) {
                    mp.pause();
                }
            } catch (Exception ignored) {
            }
        }
    }

    public void setFillScreen(boolean fill) {
        this.fillScreen = fill;
        if (mediaType == MediaType.IMAGE && imageView != null) {
            applyImageMatrix();
            return;
        }
        MediaPlayer mp = this.mediaPlayer;
        if (mp != null && prepared && mediaType == MediaType.VIDEO) {
            try {
                updateAspectRatio(mp.getVideoWidth(), mp.getVideoHeight());
            } catch (Exception ignored) {
            }
        }
    }

    public void setPhotoRotation(int degrees) {
        this.photoRotationDegrees = ((degrees % 360) + 360) % 360;
        if (mediaType == MediaType.IMAGE && imageView != null) {
            applyImageMatrix();
        }
    }

    private void applyImageMatrix() {
        if (imageView == null || currentBitmap == null || currentBitmap.isRecycled()) {
            return;
        }
        int deg = photoRotationDegrees;
        if (deg == 0) {
            imageView.setScaleType(fillScreen
                    ? ImageView.ScaleType.CENTER_CROP
                    : ImageView.ScaleType.FIT_CENTER);
            return;
        }
        int vw = imageView.getWidth();
        int vh = imageView.getHeight();
        if (vw <= 0 || vh <= 0) {
            int[] size = resolveTargetDisplaySize();
            vw = size[0];
            vh = size[1];
        }
        int bw = currentBitmap.getWidth();
        int bh = currentBitmap.getHeight();
        if (vw <= 0 || vh <= 0 || bw <= 0 || bh <= 0) {
            return;
        }
        boolean swapped = (deg == 90 || deg == 270);
        int effectiveW = swapped ? bh : bw;
        int effectiveH = swapped ? bw : bh;
        float scaleX = (float) vw / (float) effectiveW;
        float scaleY = (float) vh / (float) effectiveH;
        float scale = fillScreen ? Math.max(scaleX, scaleY) : Math.min(scaleX, scaleY);

        Matrix matrix = new Matrix();
        matrix.postTranslate(-bw / 2f, -bh / 2f);
        matrix.postRotate(deg);
        matrix.postScale(scale, scale);
        matrix.postTranslate(vw / 2f, vh / 2f);

        imageView.setScaleType(ImageView.ScaleType.MATRIX);
        imageView.setImageMatrix(matrix);
    }

    public List<AudioTrackOption> getAudioTracks() {
        return audioTracks;
    }

    public int getSelectedAudioTrackIndex() {
        return selectedAudioTrackIndex;
    }

    public float getPlaybackSpeed() {
        return playbackSpeed;
    }

    public boolean isFillScreen() {
        return fillScreen;
    }

    public boolean isMediaPlaying() {
        if (mediaType == MediaType.IMAGE) {
            return false;
        }
        MediaPlayer mp = this.mediaPlayer;
        if (mp == null || !prepared) return false;
        try {
            return mp.isPlaying();
        } catch (IllegalStateException ignored) {
            return false;
        }
    }

    public long getMediaPositionMs() {
        if (mediaType == MediaType.IMAGE) {
            return 0L;
        }
        MediaPlayer mp = this.mediaPlayer;
        if (mp == null || !prepared) return 0L;
        try {
            return Math.max(0L, mp.getCurrentPosition());
        } catch (IllegalStateException ignored) {
            return 0L;
        }
    }

    public long getMediaDurationMs() {
        if (mediaType == MediaType.IMAGE) {
            return 0L;
        }
        MediaPlayer mp = this.mediaPlayer;
        if (mp == null || !prepared) return 0L;
        try {
            return Math.max(0L, mp.getDuration());
        } catch (IllegalStateException ignored) {
            return 0L;
        }
    }

    public void releaseResources() {
        released = true;
        releaseMediaPlayer();
        releaseBitmap();
        imageExecutor.shutdownNow();
    }

    public void releaseMediaPlayer() {
        prepared = false;
        audioTracks = Collections.emptyList();
        selectedAudioTrackIndex = -1;
        MediaPlayer mp = this.mediaPlayer;
        this.mediaPlayer = null;
        if (mp != null) {
            try {
                mp.reset();
            } catch (Exception ignored) {
            }
            try {
                mp.release();
            } catch (Exception ignored) {
            }
        }
    }

    private void releaseBitmap() {
        if (imageView != null) {
            imageView.setImageDrawable(null);
        }
        Bitmap bmp = this.currentBitmap;
        this.currentBitmap = null;
        if (bmp != null && !bmp.isRecycled()) {
            bmp.recycle();
        }
    }
}
