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
    private final QueueMediaFilter queueMediaFilter;
    private final int queueIndex;
    private final int queueSize;
    private final RepeatMode repeatMode;
    private final boolean shuffleEnabled;
    private final int slideshowIntervalSec;
    private final int photoRotationDegrees;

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
        this(active, playing, positionMs, durationMs, volumePercent, statusText, targetName, mode,
                audioTracks, selectedAudioTrackIndex, playbackSpeed, fillScreen, pendingResume,
                QueueMediaFilter.ALL, -1, 0, RepeatMode.OFF, false, 8, 0);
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
            boolean pendingResume,
            QueueMediaFilter queueMediaFilter,
            int queueIndex,
            int queueSize,
            RepeatMode repeatMode,
            boolean shuffleEnabled,
            int slideshowIntervalSec,
            int photoRotationDegrees) {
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
        this.queueMediaFilter = queueMediaFilter != null ? queueMediaFilter : QueueMediaFilter.ALL;
        this.queueIndex = queueIndex;
        this.queueSize = Math.max(0, queueSize);
        this.repeatMode = repeatMode != null ? repeatMode : RepeatMode.OFF;
        this.shuffleEnabled = shuffleEnabled;
        this.slideshowIntervalSec = (slideshowIntervalSec == 5 || slideshowIntervalSec == 15) ? slideshowIntervalSec : 8;
        this.photoRotationDegrees = ((photoRotationDegrees % 360) + 360) % 360;
    }

    public PlaybackState withQueueAndSlideshow(
            boolean playingOverride,
            QueueMediaFilter filter,
            int qIndex,
            int qSize,
            RepeatMode rMode,
            boolean shuffle,
            int intervalSec,
            int rotationDeg) {
        return new PlaybackState(
                active,
                playingOverride,
                positionMs,
                durationMs,
                volumePercent,
                statusText,
                targetName,
                mode,
                audioTracks,
                selectedAudioTrackIndex,
                playbackSpeed,
                fillScreen,
                pendingResume,
                filter,
                qIndex,
                qSize,
                rMode,
                shuffle,
                intervalSec,
                rotationDeg);
    }

    public PlaybackState withVolumePercent(int nextVolumePercent) {
        return new PlaybackState(
                active,
                playing,
                positionMs,
                durationMs,
                nextVolumePercent,
                statusText,
                targetName,
                mode,
                audioTracks,
                selectedAudioTrackIndex,
                playbackSpeed,
                fillScreen,
                pendingResume,
                queueMediaFilter,
                queueIndex,
                queueSize,
                repeatMode,
                shuffleEnabled,
                slideshowIntervalSec,
                photoRotationDegrees);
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

    public QueueMediaFilter getQueueMediaFilter() {
        return queueMediaFilter;
    }

    public int getQueueIndex() {
        return queueIndex;
    }

    public int getQueueSize() {
        return queueSize;
    }

    public RepeatMode getRepeatMode() {
        return repeatMode;
    }

    public boolean isShuffleEnabled() {
        return shuffleEnabled;
    }

    public int getSlideshowIntervalSec() {
        return slideshowIntervalSec;
    }

    public int getPhotoRotationDegrees() {
        return photoRotationDegrees;
    }
}
