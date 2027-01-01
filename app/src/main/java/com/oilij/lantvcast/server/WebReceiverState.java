package com.oilij.lantvcast.server;

import com.oilij.lantvcast.model.MediaType;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

public final class WebReceiverState {

    public interface QueueSelectListener {
        void onQueueSelectRequested(int index, boolean resume);
    }

    public static final class QueueItemView {
        public final int index;
        public final String title;
        public final String resumeLabel;
        public final String mediaType;

        public QueueItemView(int index, String title, String resumeLabel) {
            this(index, title, resumeLabel, MediaType.VIDEO);
        }

        public QueueItemView(int index, String title, String resumeLabel, MediaType mediaType) {
            this.index = index;
            this.title = title != null ? title : "";
            this.resumeLabel = resumeLabel != null ? resumeLabel : "";
            this.mediaType = (mediaType != null ? mediaType : MediaType.VIDEO).name();
        }
    }

    private String streamUrl = "";
    private String title = "";
    private String token = "";
    private MediaType mediaType = MediaType.VIDEO;
    private long startSec = 0L;

    private long commandSeq = 0L;
    private String commandAction = "";
    private double commandValue = 0.0;

    private boolean playing = false;
    private boolean ended = false;
    private long positionMs = 0L;
    private long durationMs = 0L;
    private int volumePercent = 100;
    private float playbackSpeed = 1.0f;
    private long lastHeartbeatMs = 0L;
    private String lastError = "";

    private int currentQueueIndex = -1;
    private final List<QueueItemView> queueItems = new ArrayList<>();
    private volatile QueueSelectListener queueSelectListener;

    public void setQueueSelectListener(QueueSelectListener listener) {
        this.queueSelectListener = listener;
    }

    public synchronized void setMedia(String streamUrl, String title, String token) {
        setMedia(streamUrl, title, token, MediaType.VIDEO, 0L);
    }

    public synchronized void setMedia(String streamUrl, String title, String token, long startPositionMs) {
        setMedia(streamUrl, title, token, MediaType.VIDEO, startPositionMs);
    }

    public synchronized void setMedia(
            String streamUrl,
            String title,
            String token,
            MediaType mediaType,
            long startPositionMs) {
        this.streamUrl = streamUrl != null ? streamUrl : "";
        this.title = title != null ? title : "";
        this.token = token != null ? token : "";
        this.mediaType = mediaType != null ? mediaType : MediaType.VIDEO;
        this.startSec = (this.mediaType != MediaType.IMAGE && startPositionMs >= 5_000L)
                ? (startPositionMs / 1000L)
                : 0L;
        this.playing = false;
        this.ended = false;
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
        this.mediaType = MediaType.VIDEO;
        this.startSec = 0L;
        this.playing = false;
        this.ended = false;
        this.positionMs = 0L;
        this.durationMs = 0L;
        this.playbackSpeed = 1.0f;
        enqueueCommandLocked("stop", 0.0);
    }

    public synchronized void setQueueSnapshot(int currentIndex, List<QueueItemView> items) {
        this.currentQueueIndex = currentIndex;
        this.queueItems.clear();
        if (items != null) {
            this.queueItems.addAll(items);
        }
    }

    public synchronized void enqueueCommand(String action, double value) {
        if ("seek".equals(action) || "play".equals(action) || "reload".equals(action)) {
            this.ended = false;
        }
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
            root.put("mediaType", mediaType.name());
            root.put("startSec", startSec);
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

    public synchronized String buildQueueJson() {
        JSONObject root = new JSONObject();
        try {
            root.put("currentIndex", currentQueueIndex);
            JSONArray arr = new JSONArray();
            for (QueueItemView item : queueItems) {
                JSONObject obj = new JSONObject();
                obj.put("index", item.index);
                obj.put("title", item.title);
                obj.put("resumeLabel", item.resumeLabel);
                obj.put("mediaType", item.mediaType);
                arr.put(obj);
            }
            root.put("items", arr);
        } catch (JSONException ignored) {
        }
        return root.toString();
    }

    public boolean handleSelectJson(String jsonBody) {
        if (jsonBody == null || jsonBody.trim().isEmpty()) {
            return false;
        }
        try {
            JSONObject obj = new JSONObject(jsonBody);
            int index = obj.optInt("index", -1);
            boolean resume = obj.optBoolean("resume", true);
            int queueSize;
            synchronized (this) {
                queueSize = queueItems.size();
            }
            if (index < 0 || index >= queueSize) {
                return false;
            }
            QueueSelectListener listener = this.queueSelectListener;
            if (listener != null) {
                listener.onQueueSelectRequested(index, resume);
            }
            return true;
        } catch (JSONException ex) {
            return false;
        }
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
            if (obj.has("ended")) {
                boolean reportedEnded = obj.optBoolean("ended", false);
                this.ended = !this.playing && reportedEnded;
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
                ended,
                positionMs,
                durationMs,
                volumePercent,
                playbackSpeed,
                lastError,
                title,
                streamUrl,
                token,
                mediaType
        );
    }

    public static final class Snapshot {
        public final boolean clientConnected;
        public final boolean playing;
        public final boolean ended;
        public final long positionMs;
        public final long durationMs;
        public final int volumePercent;
        public final float playbackSpeed;
        public final String lastError;
        public final String title;
        public final String streamUrl;
        public final String token;
        public final MediaType mediaType;

        public Snapshot(
                boolean clientConnected,
                boolean playing,
                boolean ended,
                long positionMs,
                long durationMs,
                int volumePercent,
                float playbackSpeed,
                String lastError,
                String title,
                String streamUrl,
                String token,
                MediaType mediaType) {
            this.clientConnected = clientConnected;
            this.playing = playing;
            this.ended = ended;
            this.positionMs = positionMs;
            this.durationMs = durationMs;
            this.volumePercent = volumePercent;
            this.playbackSpeed = playbackSpeed;
            this.lastError = lastError;
            this.title = title;
            this.streamUrl = streamUrl;
            this.token = token;
            this.mediaType = mediaType != null ? mediaType : MediaType.VIDEO;
        }
    }
}
