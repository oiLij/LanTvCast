package com.oilij.lantvcast.model;

import java.util.Objects;

public final class AudioTrackOption {

    private final int trackIndex;
    private final String label;

    public AudioTrackOption(int trackIndex, String label) {
        this.trackIndex = trackIndex;
        this.label = label != null ? label : ("Audio Track " + (trackIndex + 1));
    }

    public int getTrackIndex() {
        return trackIndex;
    }

    public String getLabel() {
        return label;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof AudioTrackOption)) return false;
        AudioTrackOption that = (AudioTrackOption) o;
        return trackIndex == that.trackIndex && Objects.equals(label, that.label);
    }

    @Override
    public int hashCode() {
        return Objects.hash(trackIndex, label);
    }

    @Override
    public String toString() {
        return label;
    }
}
