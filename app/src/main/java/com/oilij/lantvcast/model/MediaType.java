package com.oilij.lantvcast.model;

import java.util.Locale;

public enum MediaType {
    VIDEO,
    AUDIO,
    IMAGE;

    public static MediaType fromString(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return VIDEO;
        }
        String upper = raw.trim().toUpperCase(Locale.US);
        if ("AUDIO".equals(upper)) {
            return AUDIO;
        }
        if ("IMAGE".equals(upper)) {
            return IMAGE;
        }
        return VIDEO;
    }
}
