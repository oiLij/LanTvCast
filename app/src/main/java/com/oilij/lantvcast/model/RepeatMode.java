package com.oilij.lantvcast.model;

import java.util.Locale;

public enum RepeatMode {
    OFF("Off"),
    ONE("One"),
    ALL("All");

    private final String label;

    RepeatMode(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }

    public RepeatMode next() {
        if (this == OFF) {
            return ONE;
        }
        if (this == ONE) {
            return ALL;
        }
        return OFF;
    }

    public static RepeatMode fromString(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return OFF;
        }
        String upper = raw.trim().toUpperCase(Locale.US);
        for (RepeatMode mode : values()) {
            if (mode.name().equals(upper)) {
                return mode;
            }
        }
        return OFF;
    }
}
