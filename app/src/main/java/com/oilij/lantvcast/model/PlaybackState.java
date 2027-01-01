package com.oilij.lantvcast.model;

public final class PlaybackState {

    private final boolean active;
    private final boolean playing;
    private final long positionMs;
    private final long durationMs;
    private final int volumePercent;
    private final String statusText;
    private final String targetName;
    private final CastMode mode;

    public PlaybackState(
            boolean active,
            boolean playing,
            long positionMs,
            long durationMs,
            int volumePercent,
            String statusText,
            String targetName,
            CastMode mode) {
        this.active = active;
        this.playing = playing;
        this.positionMs = Math.max(0L, positionMs);
        this.durationMs = Math.max(0L, durationMs);
        this.volumePercent = volumePercent < 0 ? -1 : Math.min(100, volumePercent);
        this.statusText = statusText != null ? statusText : "";
        this.targetName = targetName != null ? targetName : "";
        this.mode = mode != null ? mode : CastMode.DLNA_PUSH;
    }

    public static PlaybackState idle(CastMode mode) {
        return new PlaybackState(false, false, 0L, 0L, 50, "Idle", "", mode);
    }

    public boolean isActive() {
        return active;
    }

    public boolean isPlaying() {
        return playing;
    }

    public long getPositionMs() {
        return positionMs;
    }

    public long getDurationMs() {
        return durationMs;
    }

    public int getVolumePercent() {
        return volumePercent;
    }

    public String getStatusText() {
        return statusText;
    }

    public String getTargetName() {
        return targetName;
    }

    public CastMode getMode() {
        return mode;
    }
}
