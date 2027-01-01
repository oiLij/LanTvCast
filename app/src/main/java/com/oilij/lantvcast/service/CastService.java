package com.oilij.lantvcast.service;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.support.v4.media.MediaMetadataCompat;
import android.support.v4.media.session.MediaSessionCompat;
import android.support.v4.media.session.PlaybackStateCompat;
import android.view.Display;

import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;
import androidx.media.app.NotificationCompat.MediaStyle;

import com.oilij.lantvcast.R;
import com.oilij.lantvcast.engine.CastEngine;
import com.oilij.lantvcast.engine.PlaybackStateListener;
import com.oilij.lantvcast.engine.dlna.DlnaCastEngine;
import com.oilij.lantvcast.engine.dlna.DlnaDiscovery;
import com.oilij.lantvcast.engine.miracast.MiracastSplitEngine;
import com.oilij.lantvcast.engine.web.WebCastEngine;
import com.oilij.lantvcast.model.CastMode;
import com.oilij.lantvcast.model.DlnaDevice;
import com.oilij.lantvcast.model.MediaItem;
import com.oilij.lantvcast.model.PlaybackState;
import com.oilij.lantvcast.net.NetworkUtils;
import com.oilij.lantvcast.prefs.CastPrefs;
import com.oilij.lantvcast.server.HttpRangeServer;
import com.oilij.lantvcast.server.WebReceiverState;
import com.oilij.lantvcast.ui.MainActivity;
import com.oilij.lantvcast.util.MediaUriHelper;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

public final class CastService extends Service implements PlaybackStateListener {

    public interface ServiceStateObserver {
        void onPlaybackStateUpdated(PlaybackState state);

        void onSecondaryDisplaysUpdated(List<Display> displays);
    }

    public static final String ACTION_START_CAST = "com.oilij.lantvcast.action.START_CAST";
    public static final String ACTION_TOGGLE_PLAY = "com.oilij.lantvcast.action.TOGGLE_PLAY";
    public static final String ACTION_SEEK_BACK = "com.oilij.lantvcast.action.SEEK_BACK";
    public static final String ACTION_SEEK_FWD = "com.oilij.lantvcast.action.SEEK_FWD";
    public static final String ACTION_STOP_CAST = "com.oilij.lantvcast.action.STOP_CAST";

    private static final String CHANNEL_ID = "cast_playback_channel";
    private static final int NOTIF_ID = 1001;
    private static final long SEEK_STEP_MS = 15000L;

    public final class LocalBinder extends Binder {
        public CastService getService() {
            return CastService.this;
        }
    }

    private final IBinder binder = new LocalBinder();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final CopyOnWriteArrayList<ServiceStateObserver> observers = new CopyOnWriteArrayList<>();

    private CastPrefs prefs;
    private WebReceiverState webReceiverState;
    private HttpRangeServer httpRangeServer;
    private DlnaDiscovery dlnaDiscovery;

    private DlnaCastEngine dlnaEngine;
    private WebCastEngine webEngine;
    private MiracastSplitEngine miracastEngine;

    private CastEngine activeEngine;
    private CastMode selectedMode = CastMode.DLNA_PUSH;
    private MediaItem currentMediaItem;
    private DlnaDevice selectedDlnaDevice;
    private PlaybackState currentPlaybackState = PlaybackState.idle(CastMode.DLNA_PUSH);

    private MediaSessionCompat mediaSession;
    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;

    @Override
    public void onCreate() {
        super.onCreate();
        prefs = new CastPrefs(this);
        selectedMode = prefs.getLastWorkingMode();
        currentPlaybackState = PlaybackState.idle(selectedMode);

        webReceiverState = new WebReceiverState();
        httpRangeServer = new HttpRangeServer(this, webReceiverState);
        dlnaDiscovery = new DlnaDiscovery(this);

        dlnaEngine = new DlnaCastEngine();
        webEngine = new WebCastEngine(webReceiverState);
        miracastEngine = new MiracastSplitEngine(this);

        dlnaEngine.setListener(this);
        webEngine.setListener(this);
        miracastEngine.setListener(this);
        miracastEngine.setDisplayAvailabilityListener(displays ->
                mainHandler.post(() -> {
                    for (ServiceStateObserver obs : observers) {
                        obs.onSecondaryDisplaysUpdated(displays);
                    }
                }));

        createNotificationChannel();
        initMediaSession();
        initLocks();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && intent.getAction() != null) {
            String action = intent.getAction();
            if (ACTION_TOGGLE_PLAY.equals(action)) {
                togglePlayPause();
            } else if (ACTION_SEEK_BACK.equals(action)) {
                seekBy(-SEEK_STEP_MS);
            } else if (ACTION_SEEK_FWD.equals(action)) {
                seekBy(SEEK_STEP_MS);
            } else if (ACTION_STOP_CAST.equals(action)) {
                stopCast();
            } else if (ACTION_START_CAST.equals(action)) {
                promoteToForeground();
            }
        }
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    @Override
    public void onDestroy() {
        stopActiveEngineOnly();
        if (dlnaDiscovery != null) {
            dlnaDiscovery.stopScan();
        }
        if (miracastEngine != null) {
            miracastEngine.release();
        }
        if (httpRangeServer != null) {
            httpRangeServer.stop();
        }
        releaseLocks();
        if (mediaSession != null) {
            mediaSession.setActive(false);
            mediaSession.release();
            mediaSession = null;
        }
        super.onDestroy();
    }

    public void addObserver(ServiceStateObserver observer) {
        if (observer != null && !observers.contains(observer)) {
            observers.add(observer);
            observer.onPlaybackStateUpdated(currentPlaybackState);
            observer.onSecondaryDisplaysUpdated(miracastEngine.getAvailableSecondaryDisplays());
        }
    }

    public void removeObserver(ServiceStateObserver observer) {
        observers.remove(observer);
    }

    public MediaItem getCurrentMediaItem() {
        return currentMediaItem;
    }

    public void setMediaItem(MediaItem item) {
        this.currentMediaItem = item;
        if (httpRangeServer != null) {
            httpRangeServer.setCurrentItem(item);
        }
        if (activeEngine != null && activeEngine.isActive() && activeEngine == webEngine && item != null) {
            startCast();
        }
    }

    public CastMode getSelectedMode() {
        return selectedMode;
    }

    public void setSelectedMode(CastMode mode) {
        if (mode != null) {
            this.selectedMode = mode;
            if (mode == CastMode.DLNA_PUSH || mode == CastMode.WEB_RECEIVER) {
                ensureHttpServerStarted();
            }
            if (activeEngine == null || !activeEngine.isActive()) {
                onPlaybackStateChanged(PlaybackState.idle(mode));
            }
        }
    }

    public DlnaDevice getSelectedDlnaDevice() {
        return selectedDlnaDevice;
    }

    public void setSelectedDlnaDevice(DlnaDevice device) {
        this.selectedDlnaDevice = device;
        if (dlnaEngine != null) {
            dlnaEngine.setTargetDevice(device);
        }
        if (device != null && !device.getIp().isEmpty()) {
            prefs.setLastTvIp(device.getIp());
        }
    }

    public DlnaDiscovery getDlnaDiscovery() {
        return dlnaDiscovery;
    }

    public WebReceiverState getWebReceiverState() {
        return webReceiverState;
    }

    public List<Display> getMiracastDisplays() {
        return miracastEngine.getAvailableSecondaryDisplays();
    }

    public PlaybackState getCurrentPlaybackState() {
        return currentPlaybackState;
    }

    public int ensureHttpServerStarted() {
        if (httpRangeServer == null) {
            return -1;
        }
        if (!httpRangeServer.isRunning()) {
            try {
                httpRangeServer.start(prefs.getPreferredPort());
            } catch (IOException ignored) {
                return -1;
            }
        }
        return httpRangeServer.getPort();
    }

    public int getHttpPort() {
        return httpRangeServer != null && httpRangeServer.isRunning()
                ? httpRangeServer.getPort()
                : prefs.getPreferredPort();
    }

    public int getActiveHttpConnections() {
        return httpRangeServer != null ? httpRangeServer.getActiveConnections() : 0;
    }

    public long getBytesServed() {
        return httpRangeServer != null ? httpRangeServer.getBytesServed() : 0L;
    }

    public String getWebReceiverUrl() {
        String ip = NetworkUtils.getBestLocalIpv4();
        int port = getHttpPort();
        if (ip == null || ip.isEmpty()) {
            return "http://<Hotspot-IP>:" + port + "/tv";
        }
        return "http://" + ip + ":" + port + "/tv";
    }

    public String startCast() {
        if (currentMediaItem == null) {
            return getString(R.string.pick_video_first);
        }

        if (selectedMode == CastMode.DLNA_PUSH && selectedDlnaDevice == null) {
            return getString(R.string.select_tv_first);
        }
        if (selectedMode == CastMode.MIRACAST_SPLIT) {
            if (!MiracastSplitEngine.canDrawOverlays(this)) {
                return getString(R.string.need_overlay_first);
            }
            if (miracastEngine.getAvailableSecondaryDisplays().isEmpty()) {
                return getString(R.string.need_display_first);
            }
        }

        stopActiveEngineOnly();

        String streamUrl = "";
        if (selectedMode == CastMode.DLNA_PUSH || selectedMode == CastMode.WEB_RECEIVER) {
            int port = ensureHttpServerStarted();
            if (port <= 0) {
                return "Unable to start local HTTP server";
            }
            String ip = NetworkUtils.getBestLocalIpv4();
            if (ip == null || ip.isEmpty()) {
                return "Turn on Mobile Hotspot or Wi-Fi first";
            }
            httpRangeServer.setCurrentItem(currentMediaItem);
            streamUrl = "http://" + ip + ":" + port + currentMediaItem.getStreamPath();
            acquireWifiLock();
        } else {
            releaseWifiLock();
        }

        acquireWakeLock();
        promoteToForeground();

        prefs.setLastWorkingMode(selectedMode);

        if (selectedMode == CastMode.DLNA_PUSH) {
            dlnaEngine.setTargetDevice(selectedDlnaDevice);
            prefs.setLastTvIp(selectedDlnaDevice.getIp());
            activeEngine = dlnaEngine;
            dlnaEngine.start(currentMediaItem, streamUrl);
        } else if (selectedMode == CastMode.WEB_RECEIVER) {
            webEngine.setReceiverUrl(getWebReceiverUrl());
            activeEngine = webEngine;
            webEngine.start(currentMediaItem, streamUrl);
        } else {
            activeEngine = miracastEngine;
            miracastEngine.start(currentMediaItem, "");
        }
        return null;
    }

    public void play() {
        if (activeEngine != null && activeEngine.isActive()) {
            activeEngine.play();
        }
    }

    public void pause() {
        if (activeEngine != null && activeEngine.isActive()) {
            activeEngine.pause();
        }
    }

    public void togglePlayPause() {
        if (activeEngine == null || !activeEngine.isActive()) {
            return;
        }
        if (currentPlaybackState.isPlaying()) {
            activeEngine.pause();
        } else {
            activeEngine.play();
        }
    }

    public void seekTo(long positionMs) {
        if (activeEngine != null && activeEngine.isActive()) {
            long target = Math.max(0L, positionMs);
            if (currentPlaybackState.getDurationMs() > 0L) {
                target = Math.min(target, currentPlaybackState.getDurationMs());
            }
            activeEngine.seekTo(target);
        }
    }

    public void seekBy(long deltaMs) {
        if (activeEngine != null && activeEngine.isActive()) {
            seekTo(currentPlaybackState.getPositionMs() + deltaMs);
        }
    }

    public void setVolume(int percent) {
        if (activeEngine != null && activeEngine.isActive()) {
            activeEngine.setVolume(percent);
        }
    }

    public void selectAudioTrack(int trackIndex) {
        if (activeEngine != null && activeEngine.isActive()) {
            activeEngine.selectAudioTrack(trackIndex);
        }
    }

    public void setPlaybackSpeed(float speed) {
        if (activeEngine != null && activeEngine.isActive()) {
            activeEngine.setPlaybackSpeed(speed);
        }
    }

    public void setFillScreen(boolean fill) {
        if (activeEngine != null && activeEngine.isActive()) {
            activeEngine.setFillScreen(fill);
        }
    }

    public void stopCast() {
        stopActiveEngineOnly();
        releaseLocks();
        if (mediaSession != null) {
            mediaSession.setActive(false);
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE);
        onPlaybackStateChanged(PlaybackState.idle(selectedMode));
    }

    private void stopActiveEngineOnly() {
        if (activeEngine != null) {
            activeEngine.stop();
            activeEngine = null;
        }
    }

    @Override
    public void onPlaybackStateChanged(PlaybackState state) {
        this.currentPlaybackState = state;
        updateMediaSession(state);
        if (state.isActive()) {
            updateForegroundNotification(state);
        } else {
            releaseLocks();
            if (mediaSession != null) {
                mediaSession.setActive(false);
            }
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE);
        }
        mainHandler.post(() -> {
            for (ServiceStateObserver obs : observers) {
                obs.onPlaybackStateUpdated(state);
            }
        });
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.notif_channel_name),
                    NotificationManager.IMPORTANCE_LOW);
            channel.setDescription(getString(R.string.notif_channel_desc));
            channel.setShowBadge(false);
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.createNotificationChannel(channel);
            }
        }
    }

    private void initMediaSession() {
        mediaSession = new MediaSessionCompat(this, "LanTvCastSession");
        mediaSession.setCallback(new MediaSessionCompat.Callback() {
            @Override
            public void onPlay() {
                play();
            }

            @Override
            public void onPause() {
                pause();
            }

            @Override
            public void onStop() {
                stopCast();
            }

            @Override
            public void onSeekTo(long pos) {
                seekTo(pos);
            }

            @Override
            public void onRewind() {
                seekBy(-SEEK_STEP_MS);
            }

            @Override
            public void onFastForward() {
                seekBy(SEEK_STEP_MS);
            }
        });
    }

    private void updateMediaSession(PlaybackState state) {
        if (mediaSession == null) return;
        mediaSession.setActive(state.isActive());

        String title = currentMediaItem != null
                ? currentMediaItem.getDisplayName()
                : getString(R.string.app_name);
        mediaSession.setMetadata(new MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, title)
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, state.getTargetName())
                .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, state.getDurationMs())
                .build());

        int pbState;
        if (!state.isActive()) {
            pbState = PlaybackStateCompat.STATE_STOPPED;
        } else if (state.isPlaying()) {
            pbState = PlaybackStateCompat.STATE_PLAYING;
        } else {
            pbState = PlaybackStateCompat.STATE_PAUSED;
        }

        long actions = PlaybackStateCompat.ACTION_PLAY
                | PlaybackStateCompat.ACTION_PAUSE
                | PlaybackStateCompat.ACTION_PLAY_PAUSE
                | PlaybackStateCompat.ACTION_STOP
                | PlaybackStateCompat.ACTION_SEEK_TO
                | PlaybackStateCompat.ACTION_REWIND
                | PlaybackStateCompat.ACTION_FAST_FORWARD;

        mediaSession.setPlaybackState(new PlaybackStateCompat.Builder()
                .setActions(actions)
                .setState(pbState, state.getPositionMs(), state.isPlaying() ? state.getPlaybackSpeed() : 0.0f)
                .build());
    }

    private void promoteToForeground() {
        Notification notification = buildNotification(currentPlaybackState);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                    NOTIF_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        } else {
            startForeground(NOTIF_ID, notification);
        }
    }

    private void updateForegroundNotification(PlaybackState state) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.notify(NOTIF_ID, buildNotification(state));
        }
    }

    private Notification buildNotification(PlaybackState state) {
        Intent openAppIntent = new Intent(this, MainActivity.class);
        openAppIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent contentPending = PendingIntent.getActivity(
                this,
                0,
                openAppIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        PendingIntent backPending = serviceActionPendingIntent(1, ACTION_SEEK_BACK);
        PendingIntent togglePending = serviceActionPendingIntent(2, ACTION_TOGGLE_PLAY);
        PendingIntent fwdPending = serviceActionPendingIntent(3, ACTION_SEEK_FWD);
        PendingIntent stopPending = serviceActionPendingIntent(4, ACTION_STOP_CAST);

        String title = currentMediaItem != null
                ? currentMediaItem.getDisplayName()
                : getString(R.string.app_name);
        String timeStr = MediaUriHelper.formatDuration(state.getPositionMs())
                + " / "
                + MediaUriHelper.formatDuration(state.getDurationMs());
        String subText = (state.getTargetName().isEmpty() ? state.getStatusText() : state.getTargetName())
                + " · " + timeStr;

        int playPauseIcon = state.isPlaying() ? R.drawable.ic_pause : R.drawable.ic_play;
        String playPauseLabel = state.isPlaying() ? "Pause" : "Play";

        NotificationCompat.Builder builder = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_cast)
                .setContentTitle(title)
                .setContentText(subText)
                .setContentIntent(contentPending)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .addAction(R.drawable.ic_replay_15, getString(R.string.seek_back_15), backPending)
                .addAction(playPauseIcon, playPauseLabel, togglePending)
                .addAction(R.drawable.ic_forward_15, getString(R.string.seek_fwd_15), fwdPending)
                .addAction(R.drawable.ic_stop, getString(R.string.stop_cast), stopPending);

        if (mediaSession != null) {
            builder.setStyle(new MediaStyle()
                    .setMediaSession(mediaSession.getSessionToken())
                    .setShowActionsInCompactView(0, 1, 2));
        }

        return builder.build();
    }

    private PendingIntent serviceActionPendingIntent(int reqCode, String action) {
        Intent intent = new Intent(this, CastService.class);
        intent.setAction(action);
        return PendingIntent.getService(
                this,
                reqCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private void initLocks() {
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm != null) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LanTvCast::CastWakeLock");
            wakeLock.setReferenceCounted(false);
        }
        WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        if (wm != null) {
            int wifiMode = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                    ? WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                    : WifiManager.WIFI_MODE_FULL_HIGH_PERF;
            wifiLock = wm.createWifiLock(wifiMode, "LanTvCast::CastWifiLock");
            wifiLock.setReferenceCounted(false);
        }
    }

    private void acquireWakeLock() {
        if (wakeLock != null && !wakeLock.isHeld()) {
            try {
                wakeLock.acquire();
            } catch (Exception ignored) {
            }
        }
    }

    private void acquireWifiLock() {
        if (wifiLock != null && !wifiLock.isHeld()) {
            try {
                wifiLock.acquire();
            } catch (Exception ignored) {
            }
        }
    }

    private void releaseWifiLock() {
        if (wifiLock != null && wifiLock.isHeld()) {
            try {
                wifiLock.release();
            } catch (Exception ignored) {
            }
        }
    }

    private void releaseLocks() {
        releaseWifiLock();
        if (wakeLock != null && wakeLock.isHeld()) {
            try {
                wakeLock.release();
            } catch (Exception ignored) {
            }
        }
    }
}
