package com.oilij.lantvcast.engine;

import com.oilij.lantvcast.model.PlaybackState;

public interface PlaybackStateListener {
    void onPlaybackStateChanged(PlaybackState state);
}
