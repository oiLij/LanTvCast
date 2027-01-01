package com.oilij.lantvcast.engine;

import com.oilij.lantvcast.model.CastMode;
import com.oilij.lantvcast.model.PlaybackState;

public interface PlaybackStateListener {
    void onPlaybackStateChanged(PlaybackState state);

    default void onPlaybackCompleted(CastMode mode) {
    }

    default void onConnectionLost(CastMode mode, String reason) {
    }
}
