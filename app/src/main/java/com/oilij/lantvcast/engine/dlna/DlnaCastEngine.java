package com.oilij.lantvcast.engine.dlna;

import com.oilij.lantvcast.engine.CastEngine;
import com.oilij.lantvcast.engine.PlaybackStateListener;
import com.oilij.lantvcast.model.CastMode;
import com.oilij.lantvcast.model.DlnaDevice;
import com.oilij.lantvcast.model.MediaItem;
import com.oilij.lantvcast.model.PlaybackState;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

public final class DlnaCastEngine implements CastEngine {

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

    private volatile DlnaDevice targetDevice;
    private volatile PlaybackStateListener listener;
    private volatile boolean active = false;
    private volatile boolean playing = false;
    private volatile long positionMs = 0L;
    private volatile long durationMs = 0L;
    private volatile int volumePercent = 50;
    private volatile String statusText = "Idle";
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
    public void start(MediaItem item, String streamUrl) {
        DlnaDevice device = this.targetDevice;
        if (device == null || item == null || streamUrl == null || streamUrl.isEmpty()) {
            emitState(false, false, 0L, 0L, volumePercent, "Select a DLNA TV first", "");
            return;
        }

        stopPolling();
        active = true;
        playing = false;
        positionMs = 0L;
        durationMs = 0L;
        emitState(true, false, 0L, 0L, volumePercent,
                "Connecting to " + device.getFriendlyName() + "…", device.getFriendlyName());

        commandExecutor.execute(() -> {
            String avUrl = device.getAvTransportControlUrl();
            try {
                try {
                    SoapClient.stop(avUrl);
                } catch (Exception ignored) {
                    // Best-effort reset before SetAVTransportURI.
                }

                try {
                    SoapClient.setAVTransportURI(avUrl, streamUrl, item, true);
                } catch (SoapClient.SoapHttpException ex) {
                    if (ex.statusCode == 500 || ex.soapFault) {
                        SoapClient.setAVTransportURI(avUrl, streamUrl, item, false);
                    } else {
                        throw ex;
                    }
                }

                SoapClient.play(avUrl);
                playing = true;
                emitState(true, true, positionMs, durationMs, volumePercent,
                        "Casting to " + device.getFriendlyName(), device.getFriendlyName());
                startPolling();
            } catch (Exception ex) {
                active = false;
                playing = false;
                String msg = ex.getMessage() != null ? ex.getMessage() : "DLNA playback error";
                emitState(false, false, 0L, 0L, volumePercent,
                        "DLNA Error: " + msg, device.getFriendlyName());
            }
        });
    }

    @Override
    public void play() {
        DlnaDevice device = this.targetDevice;
        if (!active || device == null) return;
        commandExecutor.execute(() -> {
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
        commandExecutor.execute(() -> {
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
        commandExecutor.execute(() -> {
            try {
                SoapClient.seek(device.getAvTransportControlUrl(), clamped);
                positionMs = clamped;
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
        commandExecutor.execute(() -> {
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
        stopPolling();
        DlnaDevice device = this.targetDevice;
        boolean wasActive = active;
        active = false;
        playing = false;
        positionMs = 0L;
        durationMs = 0L;
        if (wasActive && device != null) {
            commandExecutor.execute(() -> {
                try {
                    SoapClient.stop(device.getAvTransportControlUrl());
                } catch (Exception ignored) {
                }
            });
        }
        emitState(false, false, 0L, 0L, volumePercent, "Idle",
                device != null ? device.getFriendlyName() : "");
    }

    @Override
    public boolean isActive() {
        return active;
    }

    @Override
    public void setListener(PlaybackStateListener listener) {
        this.listener = listener;
    }

    private void startPolling() {
        stopPolling();
        pollFuture = pollExecutor.scheduleWithFixedDelay(
                this::pollOnce, 1000L, 1000L, TimeUnit.MILLISECONDS);
    }

    private void stopPolling() {
        ScheduledFuture<?> future = this.pollFuture;
        if (future != null) {
            future.cancel(false);
            this.pollFuture = null;
        }
    }

    private void pollOnce() {
        DlnaDevice device = this.targetDevice;
        if (!active || device == null) {
            return;
        }
        try {
            SoapClient.PositionInfo pos = SoapClient.getPositionInfo(device.getAvTransportControlUrl());
            if (pos.durationMs > 0L) {
                durationMs = pos.durationMs;
            }
            positionMs = pos.relTimeMs;

            String transport = SoapClient.getTransportInfo(device.getAvTransportControlUrl());
            if ("PLAYING".equalsIgnoreCase(transport)) {
                playing = true;
                statusText = "Playing on " + device.getFriendlyName();
            } else if ("PAUSED_PLAYBACK".equalsIgnoreCase(transport)) {
                playing = false;
                statusText = "Paused on " + device.getFriendlyName();
            } else if ("TRANSITIONING".equalsIgnoreCase(transport)) {
                statusText = "Buffering on " + device.getFriendlyName() + "…";
            } else if ("STOPPED".equalsIgnoreCase(transport) && durationMs > 0L && positionMs >= durationMs - 2000L) {
                playing = false;
                statusText = "Finished on " + device.getFriendlyName();
            }

            if (!device.getRenderingControlUrl().isEmpty()) {
                try {
                    int vol = SoapClient.getVolume(device.getRenderingControlUrl());
                    if (vol >= 0) {
                        volumePercent = vol;
                    } else {
                        volumePercent = -1;
                    }
                } catch (Exception ignored) {
                    volumePercent = -1;
                }
            } else {
                volumePercent = -1;
            }

            emitState(active, playing, positionMs, durationMs, volumePercent,
                    statusText, device.getFriendlyName());
        } catch (Exception ignored) {
        }
    }

    private void publishCurrentState(String text) {
        DlnaDevice device = this.targetDevice;
        emitState(active, playing, positionMs, durationMs, volumePercent,
                text, device != null ? device.getFriendlyName() : "");
    }

    private void emitState(
            boolean isActive,
            boolean isPlaying,
            long posMs,
            long durMs,
            int volPct,
            String text,
            String target) {
        this.statusText = text;
        PlaybackStateListener l = this.listener;
        if (l != null) {
            l.onPlaybackStateChanged(new PlaybackState(
                    isActive, isPlaying, posMs, durMs, volPct, text, target, CastMode.DLNA_PUSH));
        }
    }
}
