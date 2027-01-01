package com.oilij.lantvcast.prefs;

import android.content.Context;
import android.content.SharedPreferences;

import com.oilij.lantvcast.model.CastMode;
import com.oilij.lantvcast.model.QueueMediaFilter;
import com.oilij.lantvcast.model.RepeatMode;

public final class CastPrefs {

    private static final String PREFS_NAME = "lantvcast_prefs";
    private static final String KEY_LAST_WORKING_MODE = "last_working_mode";
    private static final String KEY_LAST_TV_IP = "last_tv_ip";
    private static final String KEY_PREFERRED_PORT = "preferred_port";
    private static final String KEY_QUEUE_MEDIA_FILTER = "queue_media_filter";
    private static final String KEY_SLIDESHOW_INTERVAL_SEC = "slideshow_interval_sec";
    private static final String KEY_REPEAT_MODE = "repeat_mode";
    private static final String KEY_SHUFFLE_ENABLED = "shuffle_enabled";

    private final SharedPreferences prefs;

    public CastPrefs(Context context) {
        this.prefs = context.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public CastMode getLastWorkingMode() {
        String id = prefs.getString(KEY_LAST_WORKING_MODE, CastMode.DLNA_PUSH.getId());
        return CastMode.fromId(id);
    }

    public void setLastWorkingMode(CastMode mode) {
        if (mode != null) {
            prefs.edit().putString(KEY_LAST_WORKING_MODE, mode.getId()).apply();
        }
    }

    public String getLastTvIp() {
        return prefs.getString(KEY_LAST_TV_IP, "");
    }

    public void setLastTvIp(String ip) {
        prefs.edit().putString(KEY_LAST_TV_IP, ip != null ? ip.trim() : "").apply();
    }

    public int getPreferredPort() {
        return prefs.getInt(KEY_PREFERRED_PORT, 8080);
    }

    public void setPreferredPort(int port) {
        if (port > 0 && port <= 65535) {
            prefs.edit().putInt(KEY_PREFERRED_PORT, port).apply();
        }
    }

    public QueueMediaFilter getQueueMediaFilter() {
        String id = prefs.getString(KEY_QUEUE_MEDIA_FILTER, QueueMediaFilter.ALL.getId());
        return QueueMediaFilter.fromId(id);
    }

    public void setQueueMediaFilter(QueueMediaFilter filter) {
        if (filter != null) {
            prefs.edit().putString(KEY_QUEUE_MEDIA_FILTER, filter.getId()).apply();
        }
    }

    public int getSlideshowIntervalSec() {
        int val = prefs.getInt(KEY_SLIDESHOW_INTERVAL_SEC, 8);
        if (val == 5 || val == 8 || val == 15) {
            return val;
        }
        return 8;
    }

    public void setSlideshowIntervalSec(int sec) {
        int normalized = (sec == 5 || sec == 15) ? sec : 8;
        prefs.edit().putInt(KEY_SLIDESHOW_INTERVAL_SEC, normalized).apply();
    }

    public RepeatMode getRepeatMode() {
        return RepeatMode.fromString(prefs.getString(KEY_REPEAT_MODE, RepeatMode.OFF.name()));
    }

    public void setRepeatMode(RepeatMode mode) {
        if (mode != null) {
            prefs.edit().putString(KEY_REPEAT_MODE, mode.name()).apply();
        }
    }

    public boolean isShuffleEnabled() {
        return prefs.getBoolean(KEY_SHUFFLE_ENABLED, false);
    }

    public void setShuffleEnabled(boolean enabled) {
        prefs.edit().putBoolean(KEY_SHUFFLE_ENABLED, enabled).apply();
    }
}
