package com.oilij.lantvcast.engine.web;

import com.oilij.lantvcast.engine.CastEngine;
import com.oilij.lantvcast.engine.PlaybackStateListener;
import com.oilij.lantvcast.model.CastMode;
import com.oilij.lantvcast.model.MediaItem;
import com.oilij.lantvcast.model.PlaybackState;
import com.oilij.lantvcast.server.WebReceiverState;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

public final class WebCastEngine implements CastEngine {

    private final WebReceiverState receiverState;
    private final ScheduledExecutorService ticker = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "LanTvCast-WebTick");
        t.setDaemon(true);
        return t;
    });

    private volatile PlaybackStateListener listener;
    private volatile boolean active = false;
    private volatile String receiverUrl = "";
    private ScheduledFuture<?> tickFuture;

    public WebCastEngine(WebReceiverState receiverState) {
        this.receiverState = receiverState;
    }

    public void setReceiverUrl(String receiverUrl) {
        this.receiverUrl = receiverUrl != null ? receiverUrl : "";
    }

    @Override
    public CastMode getMode() {
        return CastMode.WEB_RECEIVER;
    }

    @Override
    public void start(MediaItem item, String streamUrl) {
        if (item == null || streamUrl == null || streamUrl.isEmpty()) {
            return;
        }
        stopTicker();
        active = true;
        receiverState.setMedia(streamUrl, item.getDisplayName(), item.getStreamToken());
        publishSnapshot();
        tickFuture = ticker.scheduleWithFixedDelay(
                this::publishSnapshot, 1000L, 1000L, TimeUnit.MILLISECONDS);
    }

    @Override
    public void play() {
        if (!active) return;
        receiverState.enqueueCommand("play", 0.0);
    }

    @Override
    public void pause() {
        if (!active) return;
        receiverState.enqueueCommand("pause", 0.0);
    }

    @Override
    public void seekTo(long positionMs) {
        if (!active) return;
        double targetSec = Math.max(0L, positionMs) / 1000.0;
        receiverState.enqueueCommand("seek", targetSec);
    }

    @Override
    public void setVolume(int percent) {
        if (!active) return;
        int clamped = Math.max(0, Math.min(100, percent));
        receiverState.enqueueCommand("volume", clamped);
    }

    @Override
    public void setPlaybackSpeed(float speed) {
        if (!active) return;
        float clamped = Math.max(0.5f, Math.min(2.0f, speed));
        receiverState.enqueueCommand("speed", clamped);
        publishSnapshot();
    }

    @Override
    public void stop() {
        stopTicker();
        active = false;
        receiverState.clearMedia();
        PlaybackStateListener l = this.listener;
        if (l != null) {
            l.onPlaybackStateChanged(PlaybackState.idle(CastMode.WEB_RECEIVER));
        }
    }

    @Override
    public boolean isActive() {
        return active;
    }

    @Override
    public void setListener(PlaybackStateListener listener) {
        this.listener = listener;
    }

    private void stopTicker() {
        ScheduledFuture<?> f = this.tickFuture;
        if (f != null) {
            f.cancel(false);
            this.tickFuture = null;
        }
    }

    private void publishSnapshot() {
        if (!active) return;
        WebReceiverState.Snapshot snap = receiverState.snapshot();
        String status;
        if (snap.lastError != null && !snap.lastError.isEmpty()) {
            status = "TV Browser Error: " + snap.lastError;
        } else if (!snap.clientConnected) {
            status = receiverUrl.isEmpty()
                    ? "Open /tv in Samsung Internet"
                    : "Open " + receiverUrl + " in Samsung Internet";
        } else if (snap.playing) {
            status = "Playing in TV Browser";
        } else {
            status = "Paused in TV Browser";
        }

        String target = snap.clientConnected ? "TV Browser Connected" : "Waiting for TV";
        PlaybackStateListener l = this.listener;
        if (l != null) {
            l.onPlaybackStateChanged(new PlaybackState(
                    true,
                    snap.playing,
                    snap.positionMs,
                    snap.durationMs,
                    snap.volumePercent,
                    status,
                    target,
                    CastMode.WEB_RECEIVER,
                    java.util.Collections.emptyList(),
                    -1,
                    snap.playbackSpeed,
                    false));
        }
    }
}
