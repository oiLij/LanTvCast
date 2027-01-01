package com.oilij.lantvcast.engine;

import com.oilij.lantvcast.model.CastMode;
import com.oilij.lantvcast.model.MediaItem;

public interface CastEngine {
    CastMode getMode();

    void start(MediaItem item, String streamUrl, long startPositionMs);

    default void start(MediaItem item, String streamUrl) {
        start(item, streamUrl, 0L);
    }

    void play();

    void pause();

    void seekTo(long positionMs);

    void setVolume(int percent);

    void stop();

    boolean isActive();

    void setListener(PlaybackStateListener listener);

    default void selectAudioTrack(int trackIndex) {
    }

    default void setPlaybackSpeed(float speed) {
    }

    default void setFillScreen(boolean fill) {
    }

    default void setPhotoRotation(int degrees) {
    }
}
