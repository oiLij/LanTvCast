package com.oilij.lantvcast.engine.dlna;

import com.oilij.lantvcast.engine.CastEngine;
import com.oilij.lantvcast.engine.PlaybackStateListener;
import com.oilij.lantvcast.model.CastMode;
import com.oilij.lantvcast.model.DlnaDevice;
import com.oilij.lantvcast.model.MediaItem;
import com.oilij.lantvcast.model.MediaType;
import com.oilij.lantvcast.model.PlaybackState;

import java.util.Collections;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

public final class DlnaCastEngine implements CastEngine {

    private static final long MIN_PENDING_RESUME_MS = 5_000L;
    private static final long RESUME_WAIT_TIMEOUT_MS = 15_000L;
    private static final int MAX_RESUME_ATTEMPTS = 5;
    private static final long RESUME_RETRY_INTERVAL_MS = 2_000L;
    private static final int MAX_CONSECUTIVE_POLL_FAILURES = 2;
    private static final String MSG_CODEC_REJECTED = "TV rejected file or codec — try Miracast Split";

    private static final class CodecRejectedException extends Exception {
        CodecRejectedException(Throwable cause) {
            super(MSG_CODEC_REJECTED, cause);
        }
    }

    private final ExecutorService commandExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "LanTvCast-DlnaCmd");
        t.setDaemon(true);
        return t;
    });
    private final ScheduledExecutorService pollExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "LanTvCast-DlnaPoll");
        t.setDaemon(true);
        return t;
    });

    private final AtomicLong sessionCounter = new AtomicLong(0L);

    private volatile DlnaDevice targetDevice;
    private volatile PlaybackStateListener listener;
    private volatile boolean active = false;
    private volatile boolean playing = false;
    private volatile MediaType currentMediaType = MediaType.VIDEO;
    private volatile long positionMs = 0L;
    private volatile long durationMs = 0L;
    private volatile int volumePercent = 50;
    private volatile String statusText = "Idle";

    private volatile long pendingResumeMs = 0L;
    private volatile int resumeAttempts = 0;
    private volatile long lastResumeAttemptWallMs = 0L;
    private volatile long playSentWallMs = 0L;
    private volatile boolean sawPlaying = false;
    private volatile long lastPlayingPositionMs = 0L;
    private volatile int consecutivePollFailures = 0;

    private ScheduledFuture<?> pollFuture;

    public void setTargetDevice(DlnaDevice device) {
        this.targetDevice = device;
    }

    public DlnaDevice getTargetDevice() {
        return targetDevice;
    }

    @Override
    public CastMode getMode() {
        return CastMode.DLNA_PUSH;
    }

    @Override
    public void start(MediaItem item, String streamUrl, long startPositionMs) {
        DlnaDevice device = this.targetDevice;
        if (device == null || item == null || streamUrl == null || streamUrl.isEmpty()) {
            emitState(false, false, 0L, 0L, volumePercent, "Select a DLNA TV first", "", false);
            return;
        }

        final long gen = sessionCounter.incrementAndGet();
        final MediaType mediaType = item.getMediaType();
        final boolean isImage = (mediaType == MediaType.IMAGE);
        stopPolling();
        active = true;
        playing = false;
        currentMediaType = mediaType;
        positionMs = 0L;
        durationMs = 0L;
        pendingResumeMs = (!isImage && startPositionMs >= MIN_PENDING_RESUME_MS) ? startPositionMs : 0L;
        resumeAttempts = 0;
        lastResumeAttemptWallMs = 0L;
        playSentWallMs = 0L;
        sawPlaying = false;
        lastPlayingPositionMs = 0L;
        consecutivePollFailures = 0;

        emitState(true, false, 0L, 0L, volumePercent,
                "Connecting to " + device.getFriendlyName() + "…",
                device.getFriendlyName(), pendingResumeMs > 0L);

        commandExecutor.execute(() -> {
            if (sessionCounter.get() != gen || !active) {
                return;
            }
            String avUrl = device.getAvTransportControlUrl();
            try {
                try {
                    SoapClient.stop(avUrl);
                } catch (Exception ignored) {
                    // Best-effort reset before SetAVTransportURI.
                }

                if (sessionCounter.get() != gen || !active) {
                    return;
                }

                try {
                    SoapClient.setAVTransportURI(avUrl, streamUrl, item, true);
                } catch (SoapClient.SoapHttpException ex) {
                    if (ex.statusCode == 500 || ex.soapFault) {
                        try {
                            SoapClient.setAVTransportURI(avUrl, streamUrl, item, false);
                        } catch (SoapClient.SoapHttpException fallbackEx) {
                            throw new CodecRejectedException(fallbackEx);
                        }
                    } else {
                        throw ex;
                    }
                }

                if (sessionCounter.get() != gen || !active) {
                    return;
                }

                if (isImage) {
                    try {
                        SoapClient.play(avUrl);
                    } catch (Exception ignored) {
                        // Samsung TVs often display the photo on SetAVTransportURI and return 500 on Play.
                    }
                    playing = false;
                    emitState(true, false, 0L, 0L, volumePercent,
                            "Showing photo on TV",
                            device.getFriendlyName(), false);
                } else {
                    try {
                        SoapClient.play(avUrl);
                    } catch (SoapClient.SoapHttpException playEx) {
                        if (playEx.soapFault || playEx.statusCode == 500) {
                            throw new CodecRejectedException(playEx);
                        }
                        throw playEx;
                    }
                    playSentWallMs = System.currentTimeMillis();
                    playing = true;
                    emitState(true, true, positionMs, durationMs, volumePercent,
                            "Casting to " + device.getFriendlyName(),
                            device.getFriendlyName(), pendingResumeMs > 0L);
                }
                startPolling(gen);
            } catch (CodecRejectedException ex) {
                if (sessionCounter.get() != gen) {
                    return;
                }
                active = false;
                playing = false;
                pendingResumeMs = 0L;
                emitState(false, false, 0L, 0L, volumePercent,
                        MSG_CODEC_REJECTED, device.getFriendlyName(), false);
            } catch (Exception ex) {
                if (sessionCounter.get() != gen) {
                    return;
                }
                active = false;
                playing = false;
                pendingResumeMs = 0L;
                String msg = ex.getMessage() != null ? ex.getMessage() : "DLNA playback error";
                emitState(false, false, 0L, 0L, volumePercent,
                        "DLNA Error: " + msg, device.getFriendlyName(), false);
            }
        });
    }

    @Override
    public void play() {
        DlnaDevice device = this.targetDevice;
        if (!active || device == null) return;
        final long gen = sessionCounter.get();
        commandExecutor.execute(() -> {
            if (sessionCounter.get() != gen || !active) return;
            try {
                SoapClient.play(device.getAvTransportControlUrl());
                playing = true;
                publishCurrentState("Playing on " + device.getFriendlyName());
            } catch (Exception ex) {
                publishCurrentState("Play failed: " + ex.getMessage());
            }
        });
    }

    @Override
    public void pause() {
        DlnaDevice device = this.targetDevice;
        if (!active || device == null) return;
        final long gen = sessionCounter.get();
        commandExecutor.execute(() -> {
            if (sessionCounter.get() != gen || !active) return;
            try {
                SoapClient.pause(device.getAvTransportControlUrl());
                playing = false;
                publishCurrentState("Paused on " + device.getFriendlyName());
            } catch (Exception ex) {
                publishCurrentState("Pause failed: " + ex.getMessage());
            }
        });
    }

    @Override
    public void seekTo(long targetPositionMs) {
        DlnaDevice device = this.targetDevice;
        if (!active || device == null) return;
        long clamped = Math.max(0L, targetPositionMs);
        // Manual seek overrides any pending auto-resume target.
        pendingResumeMs = 0L;
        resumeAttempts = 0;
        final long gen = sessionCounter.get();
        commandExecutor.execute(() -> {
            if (sessionCounter.get() != gen || !active) return;
            try {
                SoapClient.seek(device.getAvTransportControlUrl(), clamped);
                positionMs = clamped;
                lastPlayingPositionMs = clamped;
                publishCurrentState(playing ? "Playing on " + device.getFriendlyName() : "Paused");
            } catch (Exception ex) {
                publishCurrentState("Seek failed: " + ex.getMessage());
            }
        });
    }

    @Override
    public void setVolume(int percent) {
        DlnaDevice device = this.targetDevice;
        if (!active || device == null) return;
        int clamped = Math.max(0, Math.min(100, percent));
        final long gen = sessionCounter.get();
        commandExecutor.execute(() -> {
            if (sessionCounter.get() != gen || !active) return;
            try {
                if (!device.getRenderingControlUrl().isEmpty()) {
                    SoapClient.setVolume(device.getRenderingControlUrl(), clamped);
                    volumePercent = clamped;
                    publishCurrentState(statusText);
                }
            } catch (Exception ignored) {
            }
        });
    }

    @Override
    public void stop() {
        sessionCounter.incrementAndGet();
        stopPolling();
        DlnaDevice device = this.targetDevice;
        boolean wasActive = active;
        active = false;
        playing = false;
        positionMs = 0L;
        durationMs = 0L;
        pendingResumeMs = 0L;
        resumeAttempts = 0;
        playSentWallMs = 0L;
        sawPlaying = false;
        lastPlayingPositionMs = 0L;
        consecutivePollFailures = 0;
        if (wasActive && device != null) {
            commandExecutor.execute(() -> {
                try {
                    SoapClient.stop(device.getAvTransportControlUrl());
                } catch (Exception ignored) {
                }
            });
        }
        emitState(false, false, 0L, 0L, volumePercent, "Idle",
                device != null ? device.getFriendlyName() : "", false);
    }

    @Override
    public boolean isActive() {
        return active;
    }

    @Override
    public void setListener(PlaybackStateListener listener) {
        this.listener = listener;
    }

    private void startPolling(long gen) {
        stopPolling();
        pollFuture = pollExecutor.scheduleWithFixedDelay(
                () -> pollOnce(gen), 1000L, 1000L, TimeUnit.MILLISECONDS);
    }

    private void stopPolling() {
        ScheduledFuture<?> future = this.pollFuture;
        if (future != null) {
            future.cancel(false);
            this.pollFuture = null;
        }
    }

    private void pollOnce(long gen) {
        DlnaDevice device = this.targetDevice;
        if (sessionCounter.get() != gen || !active || device == null) {
            return;
        }
        String avUrl = device.getAvTransportControlUrl();
        try {
            if (currentMediaType == MediaType.IMAGE) {
                SoapClient.getTransportInfo(avUrl);
                if (sessionCounter.get() != gen || !active) {
                    return;
                }
                consecutivePollFailures = 0;
                emitState(active, false, 0L, 0L, volumePercent,
                        "Showing photo on TV", device.getFriendlyName(), false);
                return;
            }

            SoapClient.PositionInfo pos = SoapClient.getPositionInfo(avUrl);
            if (sessionCounter.get() != gen || !active) {
                return;
            }
            if (pos.durationMs > 0L) {
                durationMs = pos.durationMs;
            }
            positionMs = pos.relTimeMs;

            String transport = SoapClient.getTransportInfo(avUrl);
            if (sessionCounter.get() != gen || !active) {
                return;
            }
            consecutivePollFailures = 0;

            boolean isTransportPlaying = "PLAYING".equalsIgnoreCase(transport);
            if (isTransportPlaying || positionMs > 0L) {
                sawPlaying = true;
            }

            // Wait up to 15s after Play for PLAYING or RelTime > 0, then retry seek up to 5x spaced 2s apart.
            long nowWall = System.currentTimeMillis();
            long targetResume = this.pendingResumeMs;
            if (targetResume > 0L) {
                if (isTransportPlaying || positionMs > 0L) {
                    if (lastResumeAttemptWallMs == 0L || (nowWall - lastResumeAttemptWallMs) >= RESUME_RETRY_INTERVAL_MS) {
                        lastResumeAttemptWallMs = nowWall;
                        try {
                            SoapClient.seek(avUrl, targetResume);
                            positionMs = targetResume;
                            lastPlayingPositionMs = targetResume;
                            pendingResumeMs = 0L;
                            resumeAttempts = 0;
                        } catch (Exception seekEx) {
                            resumeAttempts++;
                            if (resumeAttempts >= MAX_RESUME_ATTEMPTS) {
                                pendingResumeMs = 0L;
                                resumeAttempts = 0;
                            }
                        }
                    }
                } else if (!sawPlaying && playSentWallMs > 0L
                        && (nowWall - playSentWallMs) >= RESUME_WAIT_TIMEOUT_MS) {
                    pendingResumeMs = 0L;
                    resumeAttempts = 0;
                }
            }

            if (isTransportPlaying) {
                playing = true;
                if (pendingResumeMs == 0L && positionMs > 0L) {
                    lastPlayingPositionMs = positionMs;
                }
                statusText = pendingResumeMs > 0L
                        ? "Resuming on " + device.getFriendlyName() + "…"
                        : "Playing on " + device.getFriendlyName();
            } else if ("PAUSED_PLAYBACK".equalsIgnoreCase(transport)) {
                playing = false;
                statusText = "Paused on " + device.getFriendlyName();
            } else if ("TRANSITIONING".equalsIgnoreCase(transport)) {
                statusText = "Buffering on " + device.getFriendlyName() + "…";
            } else if ("STOPPED".equalsIgnoreCase(transport)
                    || "NO_MEDIA_PRESENT".equalsIgnoreCase(transport)) {
                if (sawPlaying) {
                    boolean reachedEnd = durationMs > 10_000L
                            && (positionMs >= durationMs - 6_000L
                            || lastPlayingPositionMs >= durationMs - 6_000L);
                    playing = false;
                    active = false;
                    pendingResumeMs = 0L;
                    stopPolling();
                    if (reachedEnd) {
                        statusText = "Finished on " + device.getFriendlyName();
                        emitState(false, false, durationMs, durationMs, volumePercent,
                                statusText, device.getFriendlyName(), false);
                        PlaybackStateListener l = this.listener;
                        if (l != null) {
                            l.onPlaybackCompleted(CastMode.DLNA_PUSH);
                        }
                    } else {
                        statusText = "Stopped on " + device.getFriendlyName();
                        emitState(false, false, lastPlayingPositionMs, durationMs, volumePercent,
                                statusText, device.getFriendlyName(), false);
                    }
                    return;
                }
            }

            if (!device.getRenderingControlUrl().isEmpty()) {
                try {
                    int vol = SoapClient.getVolume(device.getRenderingControlUrl());
                    volumePercent = vol >= 0 ? vol : -1;
                } catch (Exception ignored) {
                    volumePercent = -1;
                }
            } else {
                volumePercent = -1;
            }

            emitState(active, playing, positionMs, durationMs, volumePercent,
                    statusText, device.getFriendlyName(), pendingResumeMs > 0L);
        } catch (Exception ex) {
            if (sessionCounter.get() != gen || !active) {
                return;
            }
            consecutivePollFailures++;
            if (consecutivePollFailures >= MAX_CONSECUTIVE_POLL_FAILURES) {
                stopPolling();
                active = false;
                playing = false;
                pendingResumeMs = 0L;
                PlaybackStateListener l = this.listener;
                String msg = ex.getMessage() != null ? ex.getMessage() : "TV unreachable";
                if (l != null) {
                    l.onConnectionLost(CastMode.DLNA_PUSH, msg);
                }
            }
        }
    }

    private void publishCurrentState(String text) {
        DlnaDevice device = this.targetDevice;
        emitState(active, playing, positionMs, durationMs, volumePercent,
                text, device != null ? device.getFriendlyName() : "",
                pendingResumeMs > 0L);
    }

    private void emitState(
            boolean isActive,
            boolean isPlaying,
            long posMs,
            long durMs,
            int volPct,
            String text,
            String target,
            boolean isPendingResume) {
        this.statusText = text;
        PlaybackStateListener l = this.listener;
        if (l != null) {
            l.onPlaybackStateChanged(new PlaybackState(
                    isActive, isPlaying, posMs, durMs, volPct, text, target,
                    CastMode.DLNA_PUSH, Collections.emptyList(), -1, 1.0f, false, isPendingResume));
        }
    }
}
