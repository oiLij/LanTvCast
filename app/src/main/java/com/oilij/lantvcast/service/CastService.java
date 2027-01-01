package com.oilij.lantvcast.service;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.Uri;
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
import androidx.core.content.ContextCompat;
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
import com.oilij.lantvcast.model.HistoryEntry;
import com.oilij.lantvcast.model.MediaItem;
import com.oilij.lantvcast.model.MediaType;
import com.oilij.lantvcast.model.PlaybackState;
import com.oilij.lantvcast.model.QueueMediaFilter;
import com.oilij.lantvcast.model.RepeatMode;
import com.oilij.lantvcast.net.NetworkUtils;
import com.oilij.lantvcast.prefs.CastPrefs;
import com.oilij.lantvcast.prefs.PlaybackHistoryStore;
import com.oilij.lantvcast.server.HttpRangeServer;
import com.oilij.lantvcast.server.WebReceiverState;
import com.oilij.lantvcast.ui.NowPlayingActivity;
import com.oilij.lantvcast.util.MediaUriHelper;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public final class CastService extends Service implements PlaybackStateListener {

    public interface ServiceStateObserver {
        void onPlaybackStateUpdated(PlaybackState state);

        void onSecondaryDisplaysUpdated(List<Display> displays);

        default void onQueueUpdated(List<MediaItem> queue, int currentIndex) {
        }

        default void onHistoryUpdated(List<HistoryEntry> recent) {
        }

        default void onDlnaDeviceAutoSelected(DlnaDevice device) {
        }

        default void onServiceToast(String message) {
        }

        default void onPlaybackStarted(MediaItem item) {
        }
    }

    public static final String ACTION_START_CAST = "com.oilij.lantvcast.action.START_CAST";
    public static final String ACTION_TOGGLE_PLAY = "com.oilij.lantvcast.action.TOGGLE_PLAY";
    public static final String ACTION_SEEK_BACK = "com.oilij.lantvcast.action.SEEK_BACK";
    public static final String ACTION_SEEK_FWD = "com.oilij.lantvcast.action.SEEK_FWD";
    public static final String ACTION_PREV_TRACK = "com.oilij.lantvcast.action.PREV_TRACK";
    public static final String ACTION_NEXT_TRACK = "com.oilij.lantvcast.action.NEXT_TRACK";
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
    private final ExecutorService bgExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "LanTvCast-ServiceBg");
        t.setDaemon(true);
        return t;
    });

    private CastPrefs prefs;
    private PlaybackHistoryStore historyStore;
    private WebReceiverState webReceiverState;
    private HttpRangeServer httpRangeServer;
    private DlnaDiscovery dlnaDiscovery;

    private DlnaCastEngine dlnaEngine;
    private WebCastEngine webEngine;
    private MiracastSplitEngine miracastEngine;

    private CastEngine activeEngine;
    private CastMode selectedMode = CastMode.DLNA_PUSH;
    private final List<MediaItem> queue = new ArrayList<>();
    private final List<Integer> shuffleOrder = new ArrayList<>();
    private int currentQueueIndex = -1;
    private QueueMediaFilter activeQueueFilter = QueueMediaFilter.ALL;
    private RepeatMode repeatMode = RepeatMode.OFF;
    private boolean shuffleEnabled = false;
    private boolean autoAdvanceEnabled = true;
    private int slideshowIntervalSec = 8;
    private volatile boolean slideshowRunning = false;
    private volatile int photoRotationDegrees = 0;
    private MediaItem currentMediaItem;
    private DlnaDevice selectedDlnaDevice;
    private PlaybackState lastRawPlaybackState = PlaybackState.idle(CastMode.DLNA_PUSH);
    private PlaybackState currentPlaybackState = PlaybackState.idle(CastMode.DLNA_PUSH);

    private volatile boolean userStopped = false;
    private volatile long lastKnownPosMs = 0L;
    private volatile long lastKnownDurMs = 0L;
    private volatile boolean sawPlayingState = false;
    private volatile boolean completionHandledForSession = false;

    private final Runnable slideshowAdvanceRunnable = this::onSlideshowIntervalElapsed;

    private MediaSessionCompat mediaSession;
    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;

    @Override
    public void onCreate() {
        super.onCreate();
        prefs = new CastPrefs(this);
        historyStore = new PlaybackHistoryStore(this);
        selectedMode = prefs.getLastWorkingMode();
        activeQueueFilter = prefs.getQueueMediaFilter();
        slideshowIntervalSec = prefs.getSlideshowIntervalSec();
        repeatMode = prefs.getRepeatMode();
        shuffleEnabled = prefs.isShuffleEnabled();
        lastRawPlaybackState = PlaybackState.idle(selectedMode);
        currentPlaybackState = lastRawPlaybackState.withQueueAndSlideshow(
                false, activeQueueFilter, -1, 0, repeatMode, shuffleEnabled, slideshowIntervalSec, 0);

        webReceiverState = new WebReceiverState();
        webReceiverState.setQueueSelectListener((index, resume) ->
                mainHandler.post(() -> {
                    String err = playQueueIndex(index, resume);
                    if (err != null) {
                        notifyServiceToast(err);
                    }
                }));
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
            } else if (ACTION_PREV_TRACK.equals(action)) {
                playPrevious();
            } else if (ACTION_NEXT_TRACK.equals(action)) {
                playNext(true);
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
        stopSlideshowTimer();
        saveProgressImmediate(currentMediaItem, lastKnownPosMs, lastKnownDurMs, currentPlaybackState.isPendingResume());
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
        bgExecutor.shutdownNow();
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
            observer.onQueueUpdated(getQueue(), getCurrentQueueIndex());
            observer.onHistoryUpdated(historyStore.getRecent(5));
        }
    }

    public void removeObserver(ServiceStateObserver observer) {
        observers.remove(observer);
    }

    public PlaybackHistoryStore getHistoryStore() {
        return historyStore;
    }

    public MediaItem getCurrentMediaItem() {
        return currentMediaItem;
    }

    public synchronized List<MediaItem> getQueue() {
        return new ArrayList<>(queue);
    }

    public synchronized int getCurrentQueueIndex() {
        return currentQueueIndex;
    }

    public synchronized QueueMediaFilter getActiveQueueFilter() {
        return activeQueueFilter;
    }

    public synchronized RepeatMode getRepeatMode() {
        return repeatMode;
    }

    public void cycleRepeatMode() {
        synchronized (this) {
            repeatMode = repeatMode.next();
            if (prefs != null) {
                prefs.setRepeatMode(repeatMode);
            }
        }
        republishEnrichedState();
    }

    public synchronized boolean isShuffleEnabled() {
        return shuffleEnabled;
    }

    public void toggleShuffle() {
        synchronized (this) {
            shuffleEnabled = !shuffleEnabled;
            if (prefs != null) {
                prefs.setShuffleEnabled(shuffleEnabled);
            }
            rebuildShuffleOrderLocked(currentQueueIndex);
        }
        republishEnrichedState();
    }

    public synchronized int getSlideshowIntervalSec() {
        return slideshowIntervalSec;
    }

    public void setSlideshowIntervalSec(int sec) {
        int normalized = (sec == 5 || sec == 15) ? sec : 8;
        boolean reschedule;
        synchronized (this) {
            slideshowIntervalSec = normalized;
            if (prefs != null) {
                prefs.setSlideshowIntervalSec(normalized);
            }
            reschedule = slideshowRunning
                    && activeEngine != null
                    && activeEngine.isActive()
                    && currentMediaItem != null
                    && currentMediaItem.getMediaType() == MediaType.IMAGE;
        }
        if (reschedule) {
            scheduleSlideshowTick();
        }
        republishEnrichedState();
    }

    public void cycleSlideshowInterval() {
        int current = getSlideshowIntervalSec();
        int next = (current == 5) ? 8 : (current == 8 ? 15 : 5);
        setSlideshowIntervalSec(next);
    }

    public synchronized boolean isAutoAdvanceEnabled() {
        return autoAdvanceEnabled;
    }

    public synchronized void setAutoAdvanceEnabled(boolean enabled) {
        this.autoAdvanceEnabled = enabled;
    }

    public void setQueue(List<MediaItem> items, int startIndex) {
        setQueue(items, startIndex, activeQueueFilter);
    }

    public void setQueue(List<MediaItem> items, int startIndex, QueueMediaFilter filter) {
        QueueMediaFilter effectiveFilter = filter != null ? filter : QueueMediaFilter.ALL;
        MediaItem preferredItem = null;
        if (items != null && startIndex >= 0 && startIndex < items.size()) {
            preferredItem = items.get(startIndex);
        }
        synchronized (this) {
            activeQueueFilter = effectiveFilter;
            if (prefs != null) {
                prefs.setQueueMediaFilter(effectiveFilter);
            }
            queue.clear();
            List<MediaItem> filtered = effectiveFilter.filter(items);
            queue.addAll(filtered);

            if (queue.isEmpty()) {
                currentQueueIndex = -1;
                currentMediaItem = null;
            } else {
                int resolvedIndex = -1;
                if (preferredItem != null) {
                    resolvedIndex = findQueueIndexLocked(preferredItem);
                }
                if (resolvedIndex < 0) {
                    resolvedIndex = Math.max(0, Math.min(startIndex, queue.size() - 1));
                }
                currentQueueIndex = resolvedIndex;
                currentMediaItem = queue.get(currentQueueIndex);
            }
            rebuildShuffleOrderLocked(currentQueueIndex);
            if (httpRangeServer != null) {
                httpRangeServer.setCurrentItem(currentMediaItem);
            }
        }
        syncWebQueueSnapshot();
        notifyQueueUpdated();
        republishEnrichedState();
    }

    public String playFilteredQueue(
            List<MediaItem> items,
            MediaItem preferredStartItem,
            QueueMediaFilter filter,
            boolean resumeFromSaved) {
        QueueMediaFilter effectiveFilter = filter != null ? filter : QueueMediaFilter.ALL;
        List<MediaItem> filtered = effectiveFilter.filter(items);
        if (filtered.isEmpty()) {
            return getString(R.string.zero_matching_items);
        }
        int targetIndex = 0;
        synchronized (this) {
            activeQueueFilter = effectiveFilter;
            if (prefs != null) {
                prefs.setQueueMediaFilter(effectiveFilter);
            }
            queue.clear();
            queue.addAll(filtered);
            if (preferredStartItem != null) {
                int found = findQueueIndexLocked(preferredStartItem);
                if (found >= 0) {
                    targetIndex = found;
                }
            }
            currentQueueIndex = targetIndex;
            currentMediaItem = queue.get(targetIndex);
            rebuildShuffleOrderLocked(targetIndex);
            if (httpRangeServer != null) {
                httpRangeServer.setCurrentItem(currentMediaItem);
            }
        }
        syncWebQueueSnapshot();
        notifyQueueUpdated();
        return playQueueIndex(targetIndex, resumeFromSaved);
    }

    public int appendToQueue(List<MediaItem> newItems) {
        if (newItems == null || newItems.isEmpty()) {
            return 0;
        }
        int added = 0;
        synchronized (this) {
            List<MediaItem> filtered = activeQueueFilter.filter(newItems);
            if (filtered.isEmpty()) {
                return 0;
            }
            Set<String> existingUris = new HashSet<>(queue.size());
            for (MediaItem existing : queue) {
                if (existing != null && existing.getVideoUri() != null) {
                    existingUris.add(existing.getVideoUri().toString());
                }
            }
            boolean wasEmpty = queue.isEmpty();
            for (MediaItem item : filtered) {
                if (item == null || item.getVideoUri() == null) {
                    continue;
                }
                String uriStr = item.getVideoUri().toString();
                if (existingUris.add(uriStr)) {
                    queue.add(item);
                    added++;
                }
            }
            if (wasEmpty && !queue.isEmpty()) {
                currentQueueIndex = 0;
                currentMediaItem = queue.get(0);
                if (httpRangeServer != null) {
                    httpRangeServer.setCurrentItem(currentMediaItem);
                }
            }
            if (added > 0) {
                rebuildShuffleOrderLocked(currentQueueIndex);
            }
        }
        if (added > 0) {
            syncWebQueueSnapshot();
            notifyQueueUpdated();
            republishEnrichedState();
        }
        return added;
    }

    public void moveQueueItem(int fromIndex, int toIndex) {
        boolean changed = false;
        synchronized (this) {
            if (fromIndex >= 0 && fromIndex < queue.size()
                    && toIndex >= 0 && toIndex < queue.size()
                    && fromIndex != toIndex) {
                MediaItem moved = queue.remove(fromIndex);
                queue.add(toIndex, moved);
                if (currentQueueIndex == fromIndex) {
                    currentQueueIndex = toIndex;
                } else if (fromIndex < currentQueueIndex && toIndex >= currentQueueIndex) {
                    currentQueueIndex--;
                } else if (fromIndex > currentQueueIndex && toIndex <= currentQueueIndex) {
                    currentQueueIndex++;
                }
                if (currentQueueIndex >= 0 && currentQueueIndex < queue.size()) {
                    currentMediaItem = queue.get(currentQueueIndex);
                }
                rebuildShuffleOrderLocked(currentQueueIndex);
                changed = true;
            }
        }
        if (changed) {
            syncWebQueueSnapshot();
            notifyQueueUpdated();
            republishEnrichedState();
        }
    }

    public void removeQueueItem(int index) {
        boolean stoppedActive = false;
        MediaItem stoppedItem = null;
        synchronized (this) {
            if (index < 0 || index >= queue.size()) {
                return;
            }
            boolean removingActive = (index == currentQueueIndex)
                    && activeEngine != null
                    && activeEngine.isActive();
            if (removingActive) {
                stoppedActive = true;
                stoppedItem = currentMediaItem;
                userStopped = true;
                stopSlideshowTimer();
                saveProgressImmediate(stoppedItem, lastKnownPosMs, lastKnownDurMs,
                        currentPlaybackState.isPendingResume());
                stopActiveEngineOnly();
            }

            queue.remove(index);
            if (queue.isEmpty()) {
                currentQueueIndex = -1;
                currentMediaItem = null;
            } else if (index < currentQueueIndex) {
                currentQueueIndex--;
            } else if (index == currentQueueIndex) {
                if (currentQueueIndex >= queue.size()) {
                    currentQueueIndex = queue.size() - 1;
                }
                currentMediaItem = queue.get(currentQueueIndex);
            }
            rebuildShuffleOrderLocked(currentQueueIndex);

            if (httpRangeServer != null) {
                httpRangeServer.setCurrentItem(currentMediaItem);
            }
        }

        if (stoppedActive) {
            releaseLocks();
            if (mediaSession != null) {
                mediaSession.setActive(false);
            }
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE);
            onPlaybackStateChanged(PlaybackState.idle(selectedMode));
        } else {
            republishEnrichedState();
        }

        syncWebQueueSnapshot();
        notifyQueueUpdated();
    }

    public void clearQueue() {
        if (activeEngine != null && activeEngine.isActive()) {
            stopCast();
        }
        synchronized (this) {
            stopSlideshowTimer();
            queue.clear();
            shuffleOrder.clear();
            currentQueueIndex = -1;
            currentMediaItem = null;
            if (httpRangeServer != null) {
                httpRangeServer.setCurrentItem(null);
            }
        }
        syncWebQueueSnapshot();
        notifyQueueUpdated();
        republishEnrichedState();
    }

    public void setMediaItem(MediaItem item) {
        if (item == null) {
            setQueue(Collections.emptyList(), -1, activeQueueFilter);
            return;
        }
        setQueue(Collections.singletonList(item), 0, QueueMediaFilter.ALL);
        if (activeEngine != null && activeEngine.isActive() && activeEngine == webEngine) {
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

    public void startDlnaScan(String savedOrManualIp, DlnaDiscovery.DiscoveryListener listener) {
        String localIp = NetworkUtils.getBestLocalIp();
        if ((localIp == null || localIp.isEmpty())
                && (savedOrManualIp == null || savedOrManualIp.trim().isEmpty())) {
            if (listener != null) {
                listener.onScanError("Turn on Mobile Hotspot or Wi-Fi first");
                listener.onScanFinished();
            }
            return;
        }
        ensureHttpServerStarted();
        dlnaDiscovery.startScan(savedOrManualIp, listener);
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
        String ip = NetworkUtils.getBestLocalIp();
        int port = getHttpPort();
        if (ip == null || ip.isEmpty()) {
            return "http://<Hotspot-IP>:" + port + "/tv";
        }
        return "http://" + ip + ":" + port + "/tv";
    }

    public String startCast() {
        return startCast(true);
    }

    public String startCast(boolean resumeFromSaved) {
        int idx;
        synchronized (this) {
            if (currentMediaItem == null) {
                return getString(R.string.pick_video_first);
            }
            if (queue.isEmpty()) {
                queue.add(currentMediaItem);
                currentQueueIndex = 0;
            } else if (currentQueueIndex < 0 || currentQueueIndex >= queue.size()) {
                currentQueueIndex = 0;
            }
            idx = currentQueueIndex;
        }
        return playQueueIndex(idx, resumeFromSaved);
    }

    public String playQueueIndex(int index, boolean resumeFromSaved) {
        return playQueueIndexInternal(index, resumeFromSaved, false);
    }

    private String playQueueIndexInternal(int index, boolean resumeFromSaved, boolean keepSlideshowRunning) {
        MediaItem targetItem;
        synchronized (this) {
            if (index < 0 || index >= queue.size()) {
                return getString(R.string.pick_video_first);
            }
            if (!keepSlideshowRunning) {
                stopSlideshowTimer();
            }
            // Save current item's progress synchronously/immediately before switching tracks.
            if (currentMediaItem != null && activeEngine != null && activeEngine.isActive()) {
                saveProgressImmediate(currentMediaItem, lastKnownPosMs, lastKnownDurMs,
                        currentPlaybackState.isPendingResume());
            }
            currentQueueIndex = index;
            currentMediaItem = queue.get(index);
            targetItem = currentMediaItem;
            photoRotationDegrees = 0;
        }

        if (targetItem.getMediaType() != MediaType.IMAGE) {
            stopSlideshowTimer();
        }

        if (httpRangeServer != null) {
            httpRangeServer.setCurrentItem(targetItem);
        }
        syncWebQueueSnapshot();
        notifyQueueUpdated();

        long startPositionMs = 0L;
        if (resumeFromSaved && targetItem.isSeekable()) {
            long savedPos = historyStore.getSavedPositionMs(targetItem);
            if (savedPos >= HistoryEntry.MIN_RESUME_MS) {
                startPositionMs = Math.max(0L, savedPos - 3_000L);
            }
        }
        String err = startCastInternal(targetItem, startPositionMs);
        if (err == null) {
            if (keepSlideshowRunning && targetItem.getMediaType() == MediaType.IMAGE) {
                slideshowRunning = true;
                scheduleSlideshowTick();
            }
            republishEnrichedState();
            if (!keepSlideshowRunning) {
                notifyPlaybackStarted(targetItem);
            }
        }
        return err;
    }

    public String playNext(boolean userTriggered) {
        if (userTriggered) {
            stopSlideshowTimer();
        }
        int nextIdx;
        synchronized (this) {
            nextIdx = resolveNextIndexLocked(userTriggered);
            if (nextIdx < 0) {
                return "End of queue";
            }
        }
        boolean resume = !(repeatMode == RepeatMode.ONE && !userTriggered);
        return playQueueIndexInternal(nextIdx, resume, false);
    }

    public String playPrevious() {
        stopSlideshowTimer();
        int prevIdx;
        synchronized (this) {
            if (queue.isEmpty()) {
                return getString(R.string.pick_video_first);
            }
            prevIdx = resolvePrevIndexLocked();
            if (prevIdx < 0) {
                if (activeEngine != null && activeEngine.isActive()
                        && (currentMediaItem == null || currentMediaItem.isSeekable())) {
                    seekTo(0L);
                    return null;
                }
                prevIdx = 0;
            }
        }
        return playQueueIndexInternal(prevIdx, true, false);
    }

    private void rebuildShuffleOrderLocked(int anchorIndex) {
        shuffleOrder.clear();
        int n = queue.size();
        if (n <= 0) {
            return;
        }
        List<Integer> rest = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            if (i != anchorIndex) {
                rest.add(i);
            }
        }
        Collections.shuffle(rest);
        if (anchorIndex >= 0 && anchorIndex < n) {
            shuffleOrder.add(anchorIndex);
        }
        shuffleOrder.addAll(rest);
    }

    private int resolveNextIndexLocked(boolean userTriggered) {
        int n = queue.size();
        if (n <= 0) {
            return -1;
        }
        if (!userTriggered && repeatMode == RepeatMode.ONE && currentQueueIndex >= 0 && currentQueueIndex < n) {
            return currentQueueIndex;
        }
        if (shuffleEnabled) {
            if (shuffleOrder.size() != n) {
                rebuildShuffleOrderLocked(currentQueueIndex);
            }
            int pos = shuffleOrder.indexOf(currentQueueIndex);
            if (pos >= 0 && pos + 1 < shuffleOrder.size()) {
                return shuffleOrder.get(pos + 1);
            }
            if (repeatMode == RepeatMode.ALL && !shuffleOrder.isEmpty()) {
                return shuffleOrder.get(0);
            }
            return -1;
        }
        if (currentQueueIndex + 1 < n) {
            return currentQueueIndex + 1;
        }
        if (repeatMode == RepeatMode.ALL) {
            return 0;
        }
        return -1;
    }

    private int resolvePrevIndexLocked() {
        int n = queue.size();
        if (n <= 0) {
            return -1;
        }
        if (shuffleEnabled) {
            if (shuffleOrder.size() != n) {
                rebuildShuffleOrderLocked(currentQueueIndex);
            }
            int pos = shuffleOrder.indexOf(currentQueueIndex);
            if (pos > 0) {
                return shuffleOrder.get(pos - 1);
            }
            if (repeatMode == RepeatMode.ALL && !shuffleOrder.isEmpty()) {
                return shuffleOrder.get(shuffleOrder.size() - 1);
            }
            return -1;
        }
        if (currentQueueIndex > 0) {
            return currentQueueIndex - 1;
        }
        if (repeatMode == RepeatMode.ALL) {
            return n - 1;
        }
        return -1;
    }

    public void playHistoryEntry(HistoryEntry entry, boolean resumeFromSaved) {
        if (entry == null || entry.getUriString().isEmpty()) {
            notifyServiceToast(getString(R.string.recent_file_unavailable));
            return;
        }
        bgExecutor.execute(() -> {
            Uri uri = Uri.parse(entry.getUriString());
            if (!MediaUriHelper.canReadUri(this, uri)) {
                notifyServiceToast(getString(R.string.recent_file_unavailable));
                return;
            }
            MediaItem resolved = MediaUriHelper.resolveMediaItem(this, uri);
            MediaItem item = resolved != null ? resolved : entry.toMediaItem();

            int targetIndex;
            synchronized (this) {
                if (activeQueueFilter != QueueMediaFilter.ALL && !activeQueueFilter.matches(item)) {
                    activeQueueFilter = QueueMediaFilter.ALL;
                    if (prefs != null) {
                        prefs.setQueueMediaFilter(QueueMediaFilter.ALL);
                    }
                    queue.clear();
                }
                int existingIdx = findQueueIndexLocked(item);
                if (existingIdx >= 0) {
                    targetIndex = existingIdx;
                } else {
                    queue.add(0, item);
                    targetIndex = 0;
                }
                currentQueueIndex = targetIndex;
                currentMediaItem = queue.get(targetIndex);
                rebuildShuffleOrderLocked(targetIndex);
            }
            if (httpRangeServer != null) {
                httpRangeServer.setCurrentItem(item);
            }
            syncWebQueueSnapshot();
            notifyQueueUpdated();

            mainHandler.post(() -> {
                if (selectedMode == CastMode.DLNA_PUSH && selectedDlnaDevice == null) {
                    autoEnsureDlnaAndCast(targetIndex, resumeFromSaved);
                } else {
                    String err = playQueueIndex(targetIndex, resumeFromSaved);
                    if (err != null) {
                        notifyServiceToast(err);
                    }
                }
            });
        });
    }

    private void autoEnsureDlnaAndCast(int queueIndex, boolean resumeFromSaved) {
        String lastIp = prefs.getLastTvIp();
        final AtomicBoolean castTriggered = new AtomicBoolean(false);
        DlnaDiscovery.DiscoveryListener listener = new DlnaDiscovery.DiscoveryListener() {
            @Override
            public void onDeviceFound(DlnaDevice device) {
                if (device != null && castTriggered.compareAndSet(false, true)) {
                    mainHandler.post(() -> {
                        setSelectedDlnaDevice(device);
                        for (ServiceStateObserver obs : observers) {
                            obs.onDlnaDeviceAutoSelected(device);
                        }
                        String err = playQueueIndex(queueIndex, resumeFromSaved);
                        if (err != null) {
                            notifyServiceToast(err);
                        }
                    });
                }
            }

            @Override
            public void onScanFinished() {
                if (!castTriggered.get()) {
                    notifyServiceToast(getString(R.string.select_tv_first));
                }
            }

            @Override
            public void onScanError(String message) {
                if (!castTriggered.get()) {
                    notifyServiceToast(message != null ? message : getString(R.string.select_tv_first));
                }
            }
        };

        if (lastIp != null && !lastIp.trim().isEmpty()) {
            String localIp = NetworkUtils.getBestLocalIp();
            if (localIp == null || localIp.isEmpty()) {
                notifyServiceToast("Turn on Mobile Hotspot or Wi-Fi first");
                return;
            }
            ensureHttpServerStarted();
            dlnaDiscovery.probeSingleTarget(lastIp.trim(), listener);
        } else {
            startDlnaScan("", listener);
        }
    }

    private int findQueueIndexLocked(MediaItem item) {
        if (item == null) return -1;
        String uriStr = item.getVideoUri() != null ? item.getVideoUri().toString() : "";
        for (int i = 0; i < queue.size(); i++) {
            MediaItem q = queue.get(i);
            String qUri = q.getVideoUri() != null ? q.getVideoUri().toString() : "";
            if (!uriStr.isEmpty() && uriStr.equals(qUri)) {
                return i;
            }
            if (item.getFileSizeBytes() > 0L
                    && item.getFileSizeBytes() == q.getFileSizeBytes()
                    && item.getDisplayName().equals(q.getDisplayName())) {
                return i;
            }
        }
        return -1;
    }

    private String startCastInternal(MediaItem item, long startPositionMs) {
        if (item == null) {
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

        userStopped = false;
        lastKnownPosMs = 0L;
        lastKnownDurMs = 0L;
        sawPlayingState = false;
        completionHandledForSession = false;
        photoRotationDegrees = 0;
        if (item.getMediaType() != MediaType.IMAGE) {
            stopSlideshowTimer();
        }

        String streamUrl = "";
        if (selectedMode == CastMode.DLNA_PUSH || selectedMode == CastMode.WEB_RECEIVER) {
            int port = ensureHttpServerStarted();
            if (port <= 0) {
                return "Unable to start local HTTP server";
            }
            String ip = NetworkUtils.getBestLocalIp();
            if (ip == null || ip.isEmpty()) {
                return "Turn on Mobile Hotspot or Wi-Fi first";
            }
            httpRangeServer.setCurrentItem(item);
            streamUrl = "http://" + ip + ":" + port + item.getStreamPath();
            acquireWifiLock();
        } else {
            releaseWifiLock();
        }

        acquireWakeLock();
        startForegroundCompat();
        promoteToForeground();

        prefs.setLastWorkingMode(selectedMode);
        bgExecutor.execute(() -> {
            historyStore.recordStarted(item);
            syncWebQueueSnapshot();
            notifyHistoryUpdated();
        });

        if (selectedMode == CastMode.DLNA_PUSH) {
            dlnaEngine.setTargetDevice(selectedDlnaDevice);
            prefs.setLastTvIp(selectedDlnaDevice.getIp());
            activeEngine = dlnaEngine;
            dlnaEngine.start(item, streamUrl, startPositionMs);
        } else if (selectedMode == CastMode.WEB_RECEIVER) {
            webEngine.setReceiverUrl(getWebReceiverUrl());
            activeEngine = webEngine;
            webEngine.start(item, streamUrl, startPositionMs);
        } else {
            activeEngine = miracastEngine;
            miracastEngine.start(item, "", startPositionMs);
        }
        return null;
    }

    private void startForegroundCompat() {
        try {
            Intent fgIntent = new Intent(this, CastService.class);
            fgIntent.setAction(ACTION_START_CAST);
            ContextCompat.startForegroundService(this, fgIntent);
        } catch (Exception ignored) {
        }
    }

    public void play() {
        if (activeEngine != null && activeEngine.isActive()) {
            if (currentMediaItem != null && currentMediaItem.getMediaType() == MediaType.IMAGE) {
                startSlideshow();
            } else {
                activeEngine.play();
            }
        }
    }

    public void pause() {
        if (activeEngine != null && activeEngine.isActive()) {
            if (currentMediaItem != null && currentMediaItem.getMediaType() == MediaType.IMAGE) {
                pauseSlideshow();
            } else {
                saveProgressImmediate(currentMediaItem, lastKnownPosMs, lastKnownDurMs,
                        currentPlaybackState.isPendingResume());
                activeEngine.pause();
            }
        }
    }

    public void togglePlayPause() {
        if (activeEngine == null || !activeEngine.isActive()) {
            return;
        }
        if (currentMediaItem != null && currentMediaItem.getMediaType() == MediaType.IMAGE) {
            if (slideshowRunning) {
                pauseSlideshow();
            } else {
                startSlideshow();
            }
            return;
        }
        if (currentPlaybackState.isPlaying()) {
            pause();
        } else {
            play();
        }
    }

    private void startSlideshow() {
        if (activeEngine == null || !activeEngine.isActive()
                || currentMediaItem == null || currentMediaItem.getMediaType() != MediaType.IMAGE) {
            return;
        }
        slideshowRunning = true;
        scheduleSlideshowTick();
        republishEnrichedState();
    }

    private void pauseSlideshow() {
        stopSlideshowTimer();
        republishEnrichedState();
    }

    private void stopSlideshowTimer() {
        slideshowRunning = false;
        mainHandler.removeCallbacks(slideshowAdvanceRunnable);
    }

    private void scheduleSlideshowTick() {
        mainHandler.removeCallbacks(slideshowAdvanceRunnable);
        if (slideshowRunning
                && activeEngine != null
                && activeEngine.isActive()
                && currentMediaItem != null
                && currentMediaItem.getMediaType() == MediaType.IMAGE) {
            mainHandler.postDelayed(slideshowAdvanceRunnable, slideshowIntervalSec * 1000L);
        }
    }

    private void onSlideshowIntervalElapsed() {
        if (!slideshowRunning
                || activeEngine == null
                || !activeEngine.isActive()
                || currentMediaItem == null
                || currentMediaItem.getMediaType() != MediaType.IMAGE) {
            stopSlideshowTimer();
            republishEnrichedState();
            return;
        }

        int nextIdx;
        boolean repeatSamePhoto;
        synchronized (this) {
            nextIdx = resolveNextIndexLocked(false);
            repeatSamePhoto = (repeatMode == RepeatMode.ONE) && nextIdx == currentQueueIndex;
        }

        if (nextIdx < 0) {
            stopSlideshowTimer();
            republishEnrichedState();
            notifyServiceToast(getString(R.string.slideshow_ended));
            return;
        }

        if (repeatSamePhoto) {
            scheduleSlideshowTick();
            return;
        }

        String err = playQueueIndexInternal(nextIdx, true, true);
        if (err != null) {
            stopSlideshowTimer();
            republishEnrichedState();
            notifyServiceToast(err);
        }
    }

    public void rotatePhoto90() {
        if (activeEngine == null || !activeEngine.isActive()
                || currentMediaItem == null || currentMediaItem.getMediaType() != MediaType.IMAGE) {
            return;
        }
        if (selectedMode == CastMode.DLNA_PUSH) {
            return;
        }
        photoRotationDegrees = (photoRotationDegrees + 90) % 360;
        activeEngine.setPhotoRotation(photoRotationDegrees);
        republishEnrichedState();
    }

    public void seekTo(long positionMs) {
        if (activeEngine != null && activeEngine.isActive()) {
            long target = Math.max(0L, positionMs);
            if (currentPlaybackState.getDurationMs() > 0L) {
                target = Math.min(target, currentPlaybackState.getDurationMs());
            }
            lastKnownPosMs = target;
            saveProgressImmediate(currentMediaItem, target, lastKnownDurMs, false);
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
        userStopped = true;
        stopSlideshowTimer();
        photoRotationDegrees = 0;
        saveProgressImmediate(currentMediaItem, lastKnownPosMs, lastKnownDurMs,
                currentPlaybackState.isPendingResume());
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

    private void republishEnrichedState() {
        PlaybackState base = lastRawPlaybackState != null
                ? lastRawPlaybackState
                : PlaybackState.idle(selectedMode);
        onPlaybackStateChanged(base);
    }

    @Override
    public void onPlaybackStateChanged(PlaybackState rawState) {
        PlaybackState base = rawState != null ? rawState : PlaybackState.idle(selectedMode);
        this.lastRawPlaybackState = base;

        if (!base.isActive()) {
            stopSlideshowTimer();
        }

        boolean isImage = currentMediaItem != null && currentMediaItem.getMediaType() == MediaType.IMAGE;
        boolean effectivePlaying = base.isActive() && (isImage ? slideshowRunning : base.isPlaying());

        QueueMediaFilter filterSnap;
        int qIndexSnap;
        int qSizeSnap;
        RepeatMode rModeSnap;
        boolean shuffleSnap;
        int intervalSnap;
        synchronized (this) {
            filterSnap = activeQueueFilter;
            qIndexSnap = currentQueueIndex;
            qSizeSnap = queue.size();
            rModeSnap = repeatMode;
            shuffleSnap = shuffleEnabled;
            intervalSnap = slideshowIntervalSec;
        }

        PlaybackState state = base.withQueueAndSlideshow(
                effectivePlaying,
                filterSnap,
                qIndexSnap,
                qSizeSnap,
                rModeSnap,
                shuffleSnap,
                intervalSnap,
                isImage ? photoRotationDegrees : 0);

        this.currentPlaybackState = state;
        if (state.isActive()) {
            if (!isImage && state.isPlaying()) {
                sawPlayingState = true;
            }
            if (state.getDurationMs() > 0L) {
                lastKnownDurMs = state.getDurationMs();
            }
            if (state.getPositionMs() > 0L && !state.isPendingResume()) {
                lastKnownPosMs = state.getPositionMs();
            }
            if (currentMediaItem != null
                    && currentMediaItem.isSeekable()
                    && !state.isPendingResume()
                    && state.isPlaying()
                    && state.getPositionMs() >= HistoryEntry.MIN_RESUME_MS) {
                final MediaItem itemSnap = currentMediaItem;
                final long posSnap = state.getPositionMs();
                final long durSnap = state.getDurationMs() > 0L ? state.getDurationMs() : lastKnownDurMs;
                bgExecutor.execute(() -> {
                    historyStore.recordProgressPeriodic(itemSnap, posSnap, durSnap);
                    syncWebQueueSnapshot();
                    notifyHistoryUpdated();
                });
            }
        }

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

    @Override
    public void onPlaybackCompleted(CastMode mode) {
        if (completionHandledForSession || userStopped) {
            return;
        }
        if (currentMediaItem != null && currentMediaItem.getMediaType() == MediaType.IMAGE) {
            return;
        }
        if (!sawPlayingState || lastKnownDurMs <= HistoryEntry.MIN_RESUME_MS) {
            return;
        }
        boolean reachedEnd = lastKnownPosMs >= lastKnownDurMs - 6_000L
                || mode == CastMode.WEB_RECEIVER
                || mode == CastMode.MIRACAST_SPLIT;
        if (!reachedEnd) {
            return;
        }
        completionHandledForSession = true;

        final MediaItem completedItem = currentMediaItem;
        final long durSnap = lastKnownDurMs;
        if (completedItem != null && completedItem.isSeekable()) {
            bgExecutor.execute(() -> {
                historyStore.markCompleted(completedItem, durSnap);
                syncWebQueueSnapshot();
                notifyHistoryUpdated();
                notifyQueueUpdated();
            });
        }

        int nextIdx = -1;
        boolean repeatOne;
        synchronized (this) {
            repeatOne = (repeatMode == RepeatMode.ONE);
            if (repeatOne || autoAdvanceEnabled || repeatMode == RepeatMode.ALL || shuffleEnabled) {
                nextIdx = resolveNextIndexLocked(false);
            }
        }
        if (nextIdx >= 0) {
            final int targetIdx = nextIdx;
            final boolean resume = !repeatOne;
            mainHandler.post(() -> {
                String err = playQueueIndexInternal(targetIdx, resume, false);
                if (err != null) {
                    notifyServiceToast(err);
                }
            });
        } else {
            mainHandler.post(() -> {
                stopActiveEngineOnly();
                releaseLocks();
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE);
                String name = completedItem != null ? completedItem.getDisplayName() : "Media";
                onPlaybackStateChanged(PlaybackState.idle(mode, "Finished · " + name));
            });
        }
    }

    @Override
    public void onConnectionLost(CastMode mode, String reason) {
        // CRITICAL: Never auto-advance and never erase resume position on TV power-off / Wi-Fi drop.
        stopSlideshowTimer();
        final MediaItem itemSnap = currentMediaItem;
        final long posSnap = lastKnownPosMs;
        final long durSnap = lastKnownDurMs;
        final boolean pendingResumeSnap = currentPlaybackState.isPendingResume();

        saveProgressImmediate(itemSnap, posSnap, durSnap, pendingResumeSnap);

        long savedPos = (itemSnap != null && itemSnap.isSeekable() && !pendingResumeSnap && posSnap >= HistoryEntry.MIN_RESUME_MS)
                ? posSnap
                : historyStore.getSavedPositionMs(itemSnap);

        String disconnectStatus = savedPos >= HistoryEntry.MIN_RESUME_MS
                ? "TV disconnected — saved resume at " + MediaUriHelper.formatDuration(savedPos)
                : "TV disconnected";

        mainHandler.post(() -> {
            activeEngine = null;
            releaseLocks();
            if (mediaSession != null) {
                mediaSession.setActive(false);
            }
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE);
            onPlaybackStateChanged(PlaybackState.idle(mode, disconnectStatus));
        });
    }

    private void saveProgressImmediate(
            MediaItem item,
            long positionMs,
            long durationMs,
            boolean wasPendingResume) {
        if (item == null || item.getMediaType() == MediaType.IMAGE
                || wasPendingResume || positionMs < HistoryEntry.MIN_RESUME_MS) {
            return;
        }
        bgExecutor.execute(() -> {
            historyStore.recordProgress(item, positionMs, durationMs);
            syncWebQueueSnapshot();
            notifyHistoryUpdated();
            notifyQueueUpdated();
        });
    }

    private void syncWebQueueSnapshot() {
        if (webReceiverState == null) {
            return;
        }
        List<MediaItem> copy;
        int curIdx;
        synchronized (this) {
            copy = new ArrayList<>(queue);
            curIdx = currentQueueIndex;
        }
        List<WebReceiverState.QueueItemView> views = new ArrayList<>(copy.size());
        for (int i = 0; i < copy.size(); i++) {
            MediaItem item = copy.get(i);
            HistoryEntry entry = item.isSeekable() ? historyStore.findEntry(item) : null;
            String resumeLabel = (entry != null && entry.hasResumePosition())
                    ? MediaUriHelper.formatDuration(entry.getPositionMs())
                    : "";
            views.add(new WebReceiverState.QueueItemView(
                    i, item.getDisplayName(), resumeLabel, item.getMediaType()));
        }
        webReceiverState.setQueueSnapshot(curIdx, views);
    }

    private void notifyQueueUpdated() {
        List<MediaItem> qCopy = getQueue();
        int idx = getCurrentQueueIndex();
        mainHandler.post(() -> {
            for (ServiceStateObserver obs : observers) {
                obs.onQueueUpdated(qCopy, idx);
            }
        });
    }

    private void notifyHistoryUpdated() {
        List<HistoryEntry> recent = historyStore.getRecent(5);
        mainHandler.post(() -> {
            for (ServiceStateObserver obs : observers) {
                obs.onHistoryUpdated(recent);
            }
        });
    }

    private void notifyServiceToast(String message) {
        if (message == null || message.isEmpty()) return;
        mainHandler.post(() -> {
            for (ServiceStateObserver obs : observers) {
                obs.onServiceToast(message);
            }
        });
    }

    private void notifyPlaybackStarted(MediaItem item) {
        mainHandler.post(() -> {
            for (ServiceStateObserver obs : observers) {
                obs.onPlaybackStarted(item);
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

            @Override
            public void onSkipToPrevious() {
                playPrevious();
            }

            @Override
            public void onSkipToNext() {
                playNext(true);
            }
        });
    }

    private void updateMediaSession(PlaybackState state) {
        if (mediaSession == null) return;
        mediaSession.setActive(state.isActive());

        boolean isImage = currentMediaItem != null && currentMediaItem.getMediaType() == MediaType.IMAGE;
        String title = currentMediaItem != null
                ? currentMediaItem.getDisplayName()
                : getString(R.string.app_name);
        mediaSession.setMetadata(new MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, title)
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, state.getTargetName())
                .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, isImage ? 0L : state.getDurationMs())
                .build());

        int pbState;
        if (!state.isActive()) {
            pbState = PlaybackStateCompat.STATE_STOPPED;
        } else if (state.isPlaying()) {
            pbState = PlaybackStateCompat.STATE_PLAYING;
        } else {
            pbState = PlaybackStateCompat.STATE_PAUSED;
        }

        long actions = PlaybackStateCompat.ACTION_STOP
                | PlaybackStateCompat.ACTION_PLAY
                | PlaybackStateCompat.ACTION_PAUSE
                | PlaybackStateCompat.ACTION_PLAY_PAUSE;
        if (!isImage) {
            actions |= PlaybackStateCompat.ACTION_SEEK_TO
                    | PlaybackStateCompat.ACTION_REWIND
                    | PlaybackStateCompat.ACTION_FAST_FORWARD;
        }
        if (getQueue().size() > 1) {
            actions |= PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS
                    | PlaybackStateCompat.ACTION_SKIP_TO_NEXT;
        }

        mediaSession.setPlaybackState(new PlaybackStateCompat.Builder()
                .setActions(actions)
                .setState(pbState, isImage ? 0L : state.getPositionMs(),
                        (!isImage && state.isPlaying()) ? state.getPlaybackSpeed() : 0.0f)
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
        Intent openAppIntent = new Intent(this, NowPlayingActivity.class);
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
        PendingIntent prevPending = serviceActionPendingIntent(5, ACTION_PREV_TRACK);
        PendingIntent nextPending = serviceActionPendingIntent(6, ACTION_NEXT_TRACK);

        boolean isImage = currentMediaItem != null && currentMediaItem.getMediaType() == MediaType.IMAGE;
        String title = currentMediaItem != null
                ? currentMediaItem.getDisplayName()
                : getString(R.string.app_name);
        String targetOrStatus = state.getTargetName().isEmpty() ? state.getStatusText() : state.getTargetName();
        String subText;
        if (isImage) {
            subText = targetOrStatus + (state.isPlaying()
                    ? " · Slideshow (" + state.getSlideshowIntervalSec() + "s)"
                    : " · Photo");
        } else {
            String timeStr = MediaUriHelper.formatDuration(state.getPositionMs())
                    + " / "
                    + MediaUriHelper.formatDuration(state.getDurationMs());
            subText = targetOrStatus + " · " + timeStr;
        }

        int playPauseIcon = state.isPlaying() ? R.drawable.ic_pause : R.drawable.ic_play;
        String playPauseLabel = state.isPlaying() ? "Pause" : "Play";

        boolean hasQueue = getQueue().size() > 1;

        NotificationCompat.Builder builder = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_cast)
                .setContentTitle(title)
                .setContentText(subText)
                .setContentIntent(contentPending)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC);

        if (isImage) {
            if (hasQueue) {
                builder.addAction(R.drawable.ic_skip_previous, getString(R.string.prev_track), prevPending)
                        .addAction(playPauseIcon, playPauseLabel, togglePending)
                        .addAction(R.drawable.ic_skip_next, getString(R.string.next_track), nextPending)
                        .addAction(R.drawable.ic_stop, getString(R.string.stop_cast), stopPending);
            } else {
                builder.addAction(playPauseIcon, playPauseLabel, togglePending)
                        .addAction(R.drawable.ic_stop, getString(R.string.stop_cast), stopPending);
            }
        } else if (hasQueue) {
            builder.addAction(R.drawable.ic_skip_previous, getString(R.string.prev_track), prevPending)
                    .addAction(playPauseIcon, playPauseLabel, togglePending)
                    .addAction(R.drawable.ic_skip_next, getString(R.string.next_track), nextPending)
                    .addAction(R.drawable.ic_stop, getString(R.string.stop_cast), stopPending);
        } else {
            builder.addAction(R.drawable.ic_replay_15, getString(R.string.seek_back_15), backPending)
                    .addAction(playPauseIcon, playPauseLabel, togglePending)
                    .addAction(R.drawable.ic_forward_15, getString(R.string.seek_fwd_15), fwdPending)
                    .addAction(R.drawable.ic_stop, getString(R.string.stop_cast), stopPending);
        }

        if (mediaSession != null) {
            MediaStyle style = new MediaStyle().setMediaSession(mediaSession.getSessionToken());
            if (isImage && !hasQueue) {
                style.setShowActionsInCompactView(0, 1);
            } else {
                style.setShowActionsInCompactView(0, 1, 2);
            }
            builder.setStyle(style);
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
