package com.oilij.lantvcast.engine.miracast;

import android.app.Presentation;
import android.content.Context;
import android.graphics.Color;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.Display;
import android.view.Gravity;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;

import com.oilij.lantvcast.model.AudioTrackOption;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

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

    private final Uri videoUri;
    private final PresentationCallback callback;

    private FrameLayout rootLayout;
    private SurfaceView surfaceView;
    private MediaPlayer mediaPlayer;
    private boolean surfaceReady = false;
    private boolean prepared = false;
    private long pendingSeekMs = -1L;

    private List<AudioTrackOption> audioTracks = Collections.emptyList();
    private int selectedAudioTrackIndex = -1;
    private float playbackSpeed = 1.0f;
    private boolean fillScreen = false;

    public CastPresentation(
            Context displayContext,
            Display display,
            Uri videoUri,
            PresentationCallback callback) {
        this(displayContext, display, videoUri, 0L, callback);
    }

    public CastPresentation(
            Context displayContext,
            Display display,
            Uri videoUri,
            long startPositionMs,
            PresentationCallback callback) {
        super(displayContext, display);
        this.videoUri = videoUri;
        this.callback = callback;
        this.pendingSeekMs = startPositionMs >= 5_000L ? startPositionMs : -1L;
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
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.CENTER);
        surfaceView.setLayoutParams(lp);
        surfaceView.getHolder().addCallback(this);

        rootLayout.addView(surfaceView);
        setContentView(rootLayout);
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        surfaceReady = true;
        initAndPrepareMediaPlayer(holder);
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        if (mediaPlayer != null && prepared) {
            updateAspectRatio(mediaPlayer.getVideoWidth(), mediaPlayer.getVideoHeight());
        }
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        surfaceReady = false;
        releaseMediaPlayer();
    }

    @Override
    protected void onStop() {
        super.onStop();
        releaseMediaPlayer();
    }

    private void initAndPrepareMediaPlayer(SurfaceHolder holder) {
        releaseMediaPlayer();
        if (videoUri == null || !surfaceReady) {
            return;
        }

        MediaPlayer mp = new MediaPlayer();
        this.mediaPlayer = mp;
        this.prepared = false;

        try {
            mp.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build());
            mp.setDataSource(getContext(), videoUri);
            mp.setDisplay(holder);
            mp.setScreenOnWhilePlaying(true);

            mp.setOnVideoSizeChangedListener((player, videoWidth, videoHeight) ->
                    updateAspectRatio(videoWidth, videoHeight));

            mp.setOnPreparedListener(player -> {
                prepared = true;
                updateAspectRatio(player.getVideoWidth(), player.getVideoHeight());
                detectAudioTracks(player);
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
                    callback.onPlaybackError("MediaPlayer error (" + what + "/" + extra + ")");
                }
                return true;
            });

            mp.prepareAsync();
        } catch (Exception ex) {
            releaseMediaPlayer();
            if (callback != null) {
                callback.onPlaybackError(ex.getMessage() != null ? ex.getMessage() : "Unable to play video");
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
            android.util.DisplayMetrics dm = getContext().getResources().getDisplayMetrics();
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
        MediaPlayer mp = this.mediaPlayer;
        if (mp != null && prepared) {
            try {
                updateAspectRatio(mp.getVideoWidth(), mp.getVideoHeight());
            } catch (Exception ignored) {
            }
        }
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
        MediaPlayer mp = this.mediaPlayer;
        if (mp == null || !prepared) return false;
        try {
            return mp.isPlaying();
        } catch (IllegalStateException ignored) {
            return false;
        }
    }

    public long getMediaPositionMs() {
        MediaPlayer mp = this.mediaPlayer;
        if (mp == null || !prepared) return 0L;
        try {
            return Math.max(0L, mp.getCurrentPosition());
        } catch (IllegalStateException ignored) {
            return 0L;
        }
    }

    public long getMediaDurationMs() {
        MediaPlayer mp = this.mediaPlayer;
        if (mp == null || !prepared) return 0L;
        try {
            return Math.max(0L, mp.getDuration());
        } catch (IllegalStateException ignored) {
            return 0L;
        }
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
}
