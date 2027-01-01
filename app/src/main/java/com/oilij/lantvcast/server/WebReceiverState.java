package com.oilij.lantvcast.server;

import org.json.JSONException;
import org.json.JSONObject;

public final class WebReceiverState {

    private String streamUrl = "";
    private String title = "";
    private String token = "";

    private long commandSeq = 0L;
    private String commandAction = "";
    private double commandValue = 0.0;

    private boolean playing = false;
    private long positionMs = 0L;
    private long durationMs = 0L;
    private int volumePercent = 100;
    private float playbackSpeed = 1.0f;
    private long lastHeartbeatMs = 0L;
    private String lastError = "";

    public synchronized void setMedia(String streamUrl, String title, String token) {
        this.streamUrl = streamUrl != null ? streamUrl : "";
        this.title = title != null ? title : "";
        this.token = token != null ? token : "";
        this.playing = false;
        this.positionMs = 0L;
        this.durationMs = 0L;
        this.playbackSpeed = 1.0f;
        this.lastError = "";
        enqueueCommandLocked("reload", 0.0);
    }

    public synchronized void clearMedia() {
        this.streamUrl = "";
        this.title = "";
        this.token = "";
        this.playing = false;
        this.positionMs = 0L;
        this.durationMs = 0L;
        this.playbackSpeed = 1.0f;
        enqueueCommandLocked("stop", 0.0);
    }

    public synchronized void enqueueCommand(String action, double value) {
        enqueueCommandLocked(action, value);
    }

    private void enqueueCommandLocked(String action, double value) {
        this.commandSeq++;
        this.commandAction = action != null ? action : "";
        this.commandValue = value;
    }

    public synchronized String buildPollResponseJson(long lastSeq) {
        JSONObject root = new JSONObject();
        try {
            root.put("streamUrl", streamUrl);
            root.put("title", title);
            root.put("token", token);
            if (commandSeq > lastSeq && !commandAction.isEmpty()) {
                JSONObject cmd = new JSONObject();
                cmd.put("seq", commandSeq);
                cmd.put("action", commandAction);
                cmd.put("value", commandValue);
                root.put("command", cmd);
            } else {
                root.put("command", JSONObject.NULL);
            }
        } catch (JSONException ignored) {
        }
        return root.toString();
    }

    public synchronized void updateTelemetryFromJson(String jsonBody) {
        if (jsonBody == null || jsonBody.trim().isEmpty()) {
            return;
        }
        try {
            JSONObject obj = new JSONObject(jsonBody);
            this.lastHeartbeatMs = System.currentTimeMillis();
            if (obj.has("playing")) {
                this.playing = obj.optBoolean("playing", this.playing);
            }
            if (obj.has("currentTimeSec") && !obj.isNull("currentTimeSec")) {
                double sec = obj.optDouble("currentTimeSec", 0.0);
                if (!Double.isNaN(sec) && sec >= 0.0) {
                    this.positionMs = (long) (sec * 1000.0);
                }
            }
            if (obj.has("durationSec") && !obj.isNull("durationSec")) {
                double dur = obj.optDouble("durationSec", 0.0);
                if (!Double.isNaN(dur) && dur >= 0.0) {
                    this.durationMs = (long) (dur * 1000.0);
                }
            }
            if (obj.has("volume") && !obj.isNull("volume")) {
                double vol = obj.optDouble("volume", 1.0);
                if (!Double.isNaN(vol)) {
                    if (vol <= 1.0 && vol >= 0.0) {
                        this.volumePercent = (int) Math.round(vol * 100.0);
                    } else {
                        this.volumePercent = Math.max(0, Math.min(100, (int) Math.round(vol)));
                    }
                }
            }
            if (obj.has("playbackRate") && !obj.isNull("playbackRate")) {
                double rate = obj.optDouble("playbackRate", 1.0);
                if (!Double.isNaN(rate) && rate >= 0.25 && rate <= 4.0) {
                    this.playbackSpeed = (float) rate;
                }
            }
            if (obj.has("error") && !obj.isNull("error")) {
                this.lastError = obj.optString("error", "");
            } else {
                this.lastError = "";
            }
        } catch (JSONException ignored) {
        }
    }

    public synchronized Snapshot snapshot() {
        boolean connected = lastHeartbeatMs > 0L
                && (System.currentTimeMillis() - lastHeartbeatMs) < 4000L;
        return new Snapshot(
                connected,
                playing,
                positionMs,
                durationMs,
                volumePercent,
                playbackSpeed,
                lastError,
                title,
                streamUrl
        );
    }

    public static final class Snapshot {
        public final boolean clientConnected;
        public final boolean playing;
        public final long positionMs;
        public final long durationMs;
        public final int volumePercent;
        public final float playbackSpeed;
        public final String lastError;
        public final String title;
        public final String streamUrl;

        public Snapshot(
                boolean clientConnected,
                boolean playing,
                long positionMs,
                long durationMs,
                int volumePercent,
                float playbackSpeed,
                String lastError,
                String title,
                String streamUrl) {
            this.clientConnected = clientConnected;
            this.playing = playing;
            this.positionMs = positionMs;
            this.durationMs = durationMs;
            this.volumePercent = volumePercent;
            this.playbackSpeed = playbackSpeed;
            this.lastError = lastError;
            this.title = title;
            this.streamUrl = streamUrl;
        }
    }
}
