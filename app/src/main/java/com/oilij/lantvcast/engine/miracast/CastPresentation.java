package com.oilij.lantvcast.engine.miracast;

import android.app.Presentation;
import android.content.Context;
import android.graphics.Color;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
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

public final class CastPresentation extends Presentation implements SurfaceHolder.Callback {

    public interface PresentationCallback {
        void onPlaybackError(String message);

        void onPlaybackCompleted();
    }

    private final Uri videoUri;
    private final PresentationCallback callback;

    private FrameLayout rootLayout;
    private SurfaceView surfaceView;
    private MediaPlayer mediaPlayer;
    private boolean surfaceReady = false;
    private boolean prepared = false;
    private long pendingSeekMs = -1L;

    public CastPresentation(
            Context displayContext,
            Display display,
            Uri videoUri,
            PresentationCallback callback) {
        super(displayContext, display);
        this.videoUri = videoUri;
        this.callback = callback;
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
                if (pendingSeekMs >= 0L) {
                    seekPlayer(pendingSeekMs);
                    pendingSeekMs = -1L;
                }
                player.start();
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

        double videoAspect = (double) videoWidth / (double) videoHeight;
        double containerAspect = (double) containerW / (double) containerH;

        int targetW;
        int targetH;
        if (videoAspect > containerAspect) {
            targetW = containerW;
            targetH = (int) Math.round(containerW / videoAspect);
        } else {
            targetH = containerH;
            targetW = (int) Math.round(containerH * videoAspect);
        }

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
