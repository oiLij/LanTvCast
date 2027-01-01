package com.oilij.lantvcast.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class PlaybackState {

    private final boolean active;
    private final boolean playing;
    private final long positionMs;
    private final long durationMs;
    private final int volumePercent;
    private final String statusText;
    private final String targetName;
    private final CastMode mode;
    private final List<AudioTrackOption> audioTracks;
    private final int selectedAudioTrackIndex;
    private final float playbackSpeed;
    private final boolean fillScreen;
    private final boolean pendingResume;

    public PlaybackState(
            boolean active,
            boolean playing,
            long positionMs,
            long durationMs,
            int volumePercent,
            String statusText,
            String targetName,
            CastMode mode) {
        this(active, playing, positionMs, durationMs, volumePercent, statusText, targetName, mode,
                Collections.emptyList(), -1, 1.0f, false, false);
    }

    public PlaybackState(
            boolean active,
            boolean playing,
            long positionMs,
            long durationMs,
            int volumePercent,
            String statusText,
            String targetName,
            CastMode mode,
            List<AudioTrackOption> audioTracks,
            int selectedAudioTrackIndex,
            float playbackSpeed,
            boolean fillScreen) {
        this(active, playing, positionMs, durationMs, volumePercent, statusText, targetName, mode,
                audioTracks, selectedAudioTrackIndex, playbackSpeed, fillScreen, false);
    }

    public PlaybackState(
            boolean active,
            boolean playing,
            long positionMs,
            long durationMs,
            int volumePercent,
            String statusText,
            String targetName,
            CastMode mode,
            List<AudioTrackOption> audioTracks,
            int selectedAudioTrackIndex,
            float playbackSpeed,
            boolean fillScreen,
            boolean pendingResume) {
        this.active = active;
        this.playing = playing;
        this.positionMs = Math.max(0L, positionMs);
        this.durationMs = Math.max(0L, durationMs);
        this.volumePercent = volumePercent < 0 ? -1 : Math.min(100, volumePercent);
        this.statusText = statusText != null ? statusText : "";
        this.targetName = targetName != null ? targetName : "";
        this.mode = mode != null ? mode : CastMode.DLNA_PUSH;
        if (audioTracks == null || audioTracks.isEmpty()) {
            this.audioTracks = Collections.emptyList();
        } else {
            this.audioTracks = Collections.unmodifiableList(new ArrayList<>(audioTracks));
        }
        this.selectedAudioTrackIndex = selectedAudioTrackIndex;
        this.playbackSpeed = (Float.isNaN(playbackSpeed) || playbackSpeed <= 0f) ? 1.0f : playbackSpeed;
        this.fillScreen = fillScreen;
        this.pendingResume = pendingResume;
    }

    public static PlaybackState idle(CastMode mode) {
        return idle(mode, "Idle");
    }

    public static PlaybackState idle(CastMode mode, String statusText) {
        return new PlaybackState(
                false, false, 0L, 0L, 50,
                statusText != null ? statusText : "Idle",
                "", mode, Collections.emptyList(), -1, 1.0f, false, false);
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

    public boolean isPendingResume() {
        return pendingResume;
    }
}
