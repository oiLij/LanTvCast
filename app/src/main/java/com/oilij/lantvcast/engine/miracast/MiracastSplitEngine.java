package com.oilij.lantvcast.engine.miracast;

import android.content.Context;
import android.hardware.display.DisplayManager;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Display;

import com.oilij.lantvcast.engine.CastEngine;
import com.oilij.lantvcast.engine.PlaybackStateListener;
import com.oilij.lantvcast.model.CastMode;
import com.oilij.lantvcast.model.MediaItem;
import com.oilij.lantvcast.model.MediaType;
import com.oilij.lantvcast.model.PlaybackState;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public final class MiracastSplitEngine implements CastEngine {

    public interface DisplayAvailabilityListener {
        void onSecondaryDisplaysChanged(List<Display> displays);
    }

    private final Context appContext;
    private final DisplayManager displayManager;
    private final AudioManager audioManager;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private volatile PlaybackStateListener listener;
    private volatile DisplayAvailabilityListener displayListener;
    private volatile boolean active = false;
    private volatile int activeDisplayId = Display.INVALID_DISPLAY;
    private volatile String activeDisplayName = "";
    private volatile MediaItem currentItem;
    private CastPresentation presentation;

    private final DisplayManager.DisplayListener sysDisplayListener =
            new DisplayManager.DisplayListener() {
                @Override
                public void onDisplayAdded(int displayId) {
                    notifyDisplaysChanged();
                }

                @Override
                public void onDisplayRemoved(int displayId) {
                    notifyDisplaysChanged();
                    if (active && displayId == activeDisplayId) {
                        stop();
                    }
                }

                @Override
                public void onDisplayChanged(int displayId) {
                    notifyDisplaysChanged();
                }
            };

    private final Runnable tickRunnable = new Runnable() {
        @Override
        public void run() {
            if (!active) {
                return;
            }
            publishState();
            mainHandler.postDelayed(this, 500L);
        }
    };

    public MiracastSplitEngine(Context context) {
        this.appContext = context.getApplicationContext();
        this.displayManager = (DisplayManager) appContext.getSystemService(Context.DISPLAY_SERVICE);
        this.audioManager = (AudioManager) appContext.getSystemService(Context.AUDIO_SERVICE);
        if (this.displayManager != null) {
            this.displayManager.registerDisplayListener(sysDisplayListener, mainHandler);
        }
    }

    public static boolean canDrawOverlays(Context context) {
        return Settings.canDrawOverlays(context);
    }

    public List<Display> getAvailableSecondaryDisplays() {
        if (displayManager == null) {
            return new ArrayList<>();
        }
        Display[] displays = displayManager.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION);
        if (displays == null || displays.length == 0) {
            return new ArrayList<>();
        }
        return Arrays.asList(displays);
    }

    public void setDisplayAvailabilityListener(DisplayAvailabilityListener listener) {
        this.displayListener = listener;
    }

    public void release() {
        stop();
        if (displayManager != null) {
            displayManager.unregisterDisplayListener(sysDisplayListener);
        }
    }

    @Override
    public CastMode getMode() {
        return CastMode.MIRACAST_SPLIT;
    }

    @Override
    public void start(MediaItem item, String streamUrl, long startPositionMs) {
        if (item == null || item.getVideoUri() == null) {
            return;
        }
        mainHandler.post(() -> startOnMainThread(item, startPositionMs));
    }

    private void startOnMainThread(MediaItem item, long startPositionMs) {
        dismissPresentationOnMainThread();

        if (!canDrawOverlays(appContext)) {
            emitError("Grant overlay permission first");
            return;
        }

        List<Display> displays = getAvailableSecondaryDisplays();
        if (displays.isEmpty()) {
            emitError("No wireless display detected");
            return;
        }

        Display targetDisplay = displays.get(0);
        Context displayContext = appContext.createDisplayContext(targetDisplay);
        activeDisplayId = targetDisplay.getDisplayId();
        activeDisplayName = targetDisplay.getName() != null
                ? targetDisplay.getName()
                : "Wireless Display";
        currentItem = item;

        try {
            presentation = new CastPresentation(
                    displayContext,
                    targetDisplay,
                    item,
                    startPositionMs,
                    new CastPresentation.PresentationCallback() {
                        @Override
                        public void onPrepared() {
                            mainHandler.post(() -> publishState());
                        }

                        @Override
                        public void onPlaybackError(String message) {
                            mainHandler.post(() -> {
                                active = false;
                                activeDisplayId = Display.INVALID_DISPLAY;
                                currentItem = null;
                                mainHandler.removeCallbacks(tickRunnable);
                                dismissPresentationOnMainThread();
                                emitError(message);
                            });
                        }

                        @Override
                        public void onPlaybackCompleted() {
                            if (item.getMediaType() == MediaType.IMAGE) {
                                return;
                            }
                            mainHandler.post(() -> {
                                publishState();
                                PlaybackStateListener l = listener;
                                if (l != null) {
                                    l.onPlaybackCompleted(CastMode.MIRACAST_SPLIT);
                                }
                            });
                        }
                    });
            presentation.show();
            active = true;
            mainHandler.removeCallbacks(tickRunnable);
            mainHandler.post(tickRunnable);
        } catch (Exception ex) {
            dismissPresentationOnMainThread();
            active = false;
            currentItem = null;
            emitError(ex.getMessage() != null ? ex.getMessage() : "Unable to start presentation");
        }
    }

    @Override
    public void play() {
        mainHandler.post(() -> {
            if (active && presentation != null) {
                presentation.playMedia();
                publishState();
            }
        });
    }

    @Override
    public void pause() {
        mainHandler.post(() -> {
            if (active && presentation != null) {
                presentation.pauseMedia();
                publishState();
            }
        });
    }

    @Override
    public void seekTo(long positionMs) {
        mainHandler.post(() -> {
            if (active && presentation != null) {
                presentation.seekToMedia(positionMs);
                publishState();
            }
        });
    }

    @Override
    public void setVolume(int percent) {
        if (audioManager == null) return;
        int clamped = Math.max(0, Math.min(100, percent));
        int maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        int targetVol = Math.round((clamped / 100f) * maxVol);
        try {
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, targetVol, 0);
        } catch (SecurityException ignored) {
        }
        mainHandler.post(this::publishState);
    }

    @Override
    public void selectAudioTrack(int trackIndex) {
        mainHandler.post(() -> {
            if (active && presentation != null) {
                presentation.selectAudioTrack(trackIndex);
                publishState();
            }
        });
    }

    @Override
    public void setPlaybackSpeed(float speed) {
        mainHandler.post(() -> {
            if (active && presentation != null) {
                presentation.setPlaybackSpeed(speed);
                publishState();
            }
        });
    }

    @Override
    public void setFillScreen(boolean fill) {
        mainHandler.post(() -> {
            if (active && presentation != null) {
                presentation.setFillScreen(fill);
                publishState();
            }
        });
    }

    @Override
    public void setPhotoRotation(int degrees) {
        mainHandler.post(() -> {
            if (active && presentation != null) {
                presentation.setPhotoRotation(degrees);
                publishState();
            }
        });
    }

    @Override
    public void stop() {
        mainHandler.post(() -> {
            active = false;
            activeDisplayId = Display.INVALID_DISPLAY;
            currentItem = null;
            mainHandler.removeCallbacks(tickRunnable);
            dismissPresentationOnMainThread();
            PlaybackStateListener l = this.listener;
            if (l != null) {
                l.onPlaybackStateChanged(PlaybackState.idle(CastMode.MIRACAST_SPLIT));
            }
        });
    }

    @Override
    public boolean isActive() {
        return active;
    }

    @Override
    public void setListener(PlaybackStateListener listener) {
        this.listener = listener;
    }

    private void dismissPresentationOnMainThread() {
        CastPresentation p = this.presentation;
        this.presentation = null;
        if (p != null) {
            try {
                p.releaseResources();
            } catch (Exception ignored) {
            }
            try {
                if (p.isShowing()) {
                    p.dismiss();
                }
            } catch (Exception ignored) {
            }
        }
    }

    private void notifyDisplaysChanged() {
        DisplayAvailabilityListener dl = this.displayListener;
        if (dl != null) {
            dl.onSecondaryDisplaysChanged(getAvailableSecondaryDisplays());
        }
    }

    private void publishState() {
        if (!active || presentation == null) {
            return;
        }
        MediaItem item = this.currentItem;
        boolean isImage = item != null && item.getMediaType() == MediaType.IMAGE;
        boolean playing = !isImage && presentation.isMediaPlaying();
        long pos = isImage ? 0L : presentation.getMediaPositionMs();
        long dur = isImage ? 0L : presentation.getMediaDurationMs();
        int volPct = getStreamMusicVolumePercent();
        String status = isImage
                ? "Showing photo on " + activeDisplayName
                : (playing ? "Playing on " : "Paused on ") + activeDisplayName;
        PlaybackStateListener l = this.listener;
        if (l != null) {
            l.onPlaybackStateChanged(new PlaybackState(
                    true,
                    playing,
                    pos,
                    dur,
                    volPct,
                    status,
                    activeDisplayName,
                    CastMode.MIRACAST_SPLIT,
                    presentation.getAudioTracks(),
                    presentation.getSelectedAudioTrackIndex(),
                    presentation.getPlaybackSpeed(),
                    presentation.isFillScreen()));
        }
    }

    private void emitError(String message) {
        PlaybackStateListener l = this.listener;
        if (l != null) {
            l.onPlaybackStateChanged(new PlaybackState(
                    false,
                    false,
                    0L,
                    0L,
                    getStreamMusicVolumePercent(),
                    message,
                    activeDisplayName,
                    CastMode.MIRACAST_SPLIT));
        }
    }

    private int getStreamMusicVolumePercent() {
        if (audioManager == null) return 50;
        int max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        if (max <= 0) return 50;
        int cur = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
        return Math.round((cur * 100f) / max);
    }
}
