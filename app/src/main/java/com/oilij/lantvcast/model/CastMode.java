package com.oilij.lantvcast.model;

public enum CastMode {
    DLNA_PUSH("dlna_push"),
    WEB_RECEIVER("web_receiver"),
    MIRACAST_SPLIT("miracast_split");

    private final String id;

    CastMode(String id) {
        this.id = id;
    }

    public String getId() {
        return id;
    }

    public static CastMode fromId(String id) {
        if (id != null) {
            for (CastMode mode : values()) {
                if (mode.id.equals(id)) {
                    return mode;
                }
            }
        }
        return DLNA_PUSH;
    }
}
