package com.oilij.lantvcast.ui;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Display;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.content.IntentCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.textfield.TextInputEditText;
import com.oilij.lantvcast.R;
import com.oilij.lantvcast.engine.dlna.DlnaDiscovery;
import com.oilij.lantvcast.engine.miracast.MiracastSplitEngine;
import com.oilij.lantvcast.model.CastMode;
import com.oilij.lantvcast.model.DlnaDevice;
import com.oilij.lantvcast.model.HistoryEntry;
import com.oilij.lantvcast.model.MediaItem;
import com.oilij.lantvcast.model.MediaType;
import com.oilij.lantvcast.model.PlaybackState;
import com.oilij.lantvcast.model.QueueMediaFilter;
import com.oilij.lantvcast.net.NetworkUtils;
import com.oilij.lantvcast.prefs.CastPrefs;
import com.oilij.lantvcast.prefs.PlaybackHistoryStore;
import com.oilij.lantvcast.server.WebReceiverState;
import com.oilij.lantvcast.service.CastService;
import com.oilij.lantvcast.util.MediaUriHelper;
import com.oilij.lantvcast.util.StoragePermissionHelper;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends AppCompatActivity implements CastService.ServiceStateObserver {

    private CastPrefs prefs;
    private PlaybackHistoryStore fallbackHistoryStore;
    private CastService castService;
    private boolean serviceBound = false;
    private boolean isActivityResumed = false;
    private boolean batteryBannerDismissed = false;
    private boolean autoScanTriggered = false;
    private boolean pendingOpenBrowserAfterGrant = false;
    private boolean suppressFilterCallback = false;

    private CastMode selectedMode = CastMode.DLNA_PUSH;
    private QueueMediaFilter activeMainFilter = QueueMediaFilter.ALL;
    private MediaItem pendingMediaItem;
    private final List<MediaItem> rawSourceItems = new ArrayList<>();
    private List<MediaItem> pendingQueue = new ArrayList<>();
    private int pendingQueueIndex = -1;
    private final List<DlnaDevice> discoveredDevices = new ArrayList<>();
    private DlnaDevice selectedDevice;

    private long lastHardwareVolumeKeyMs = 0L;
    private PlaybackState latestPlaybackState = PlaybackState.idle(CastMode.DLNA_PUSH);

    private Insets lastSystemInsets = Insets.NONE;
    private int scrollBaseLeft, scrollBaseTop, scrollBaseRight, scrollBaseBottom;
    private int topBaseLeft, topBaseTop, topBaseRight, topBaseBottom;
    private int miniBaseLeft, miniBaseTop, miniBaseRight, miniBaseBottom;

    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "LanTvCast-UiIo");
        t.setDaemon(true);
        return t;
    });
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private final Runnable statsTicker = new Runnable() {
        @Override
        public void run() {
            refreshNetworkAndServerStatus();
            uiHandler.postDelayed(this, 1000L);
        }
    };

    // Root & Top Bar
    private View layoutMainRoot;
    private View scrollMainRoot;
    private View layoutTopBar;
    private Chip chipHotspotIp;
    private MaterialCardView cardBatteryBanner;
    private MaterialButton btnDismissBattery;
    private MaterialButton btnAllowBattery;

    // Continue Watching (Last 5)
    private MaterialCardView cardContinueWatching;
    private LinearLayout llRecentList;

    // Media & Queue card
    private MaterialButton btnBrowseStorage;
    private MaterialButton btnAddFilesSaf;
    private LinearProgressIndicator progressFolderScan;
    private TextView tvFileName;
    private TextView tvFileSize;
    private Chip chipMime;
    private View layoutMainFilterBar;
    private ChipGroup chipGroupMainFilter;
    private Chip chipMainFilterAll;
    private Chip chipMainFilterVideos;
    private Chip chipMainFilterAudio;
    private Chip chipMainFilterPhotos;
    private TextView tvMainFilterZeroWarning;
    private View layoutQueueSection;
    private TextView tvQueueHeader;
    private MaterialSwitch switchAutoNext;
    private MaterialButton btnClearQueue;
    private ScrollView scrollQueueContainer;
    private LinearLayout llQueueList;

    // Mode selector cards
    private MaterialCardView cardModeDlna;
    private MaterialCardView cardModeWeb;
    private MaterialCardView cardModeMiracast;

    // Target containers
    private View layoutTargetDlna;
    private View layoutTargetWeb;
    private View layoutTargetMiracast;

    // Mode 1 views
    private MaterialButton btnScanTvs;
    private LinearProgressIndicator progressScan;
    private TextInputEditText etManualIp;
    private MaterialButton btnConnectManualIp;
    private TextView tvDlnaHint;
    private LinearLayout llDeviceList;
    private MaterialButton btnCastDlna;

    // Mode 2 views
    private TextView tvWebUrl;
    private Chip chipWebClientStatus;
    private MaterialButton btnCopyWebUrl;
    private MaterialButton btnStartWeb;

    // Mode 3 views
    private TextView tvMiracastDisplayStatus;
    private MaterialButton btnWirelessSettings;
    private MaterialButton btnGrantOverlay;
    private MaterialButton btnStartMiracast;

    // Slim Sticky Bottom Mini-Player
    private MaterialCardView cardMiniPlayer;
    private View layoutMiniPlayerContent;
    private ImageView ivMiniTypeIcon;
    private TextView tvMiniTitle;
    private TextView tvMiniSubtitle;
    private MaterialButton btnMiniPlayPause;
    private MaterialButton btnMiniStop;

    private final ActivityResultLauncher<String[]> openFilesSafLauncher =
            registerForActivityResult(new ActivityResultContracts.OpenMultipleDocuments(), uris -> {
                if (uris != null && !uris.isEmpty()) {
                    loadAndAppendMediaUris(uris);
                }
            });

    private final ActivityResultLauncher<Intent> localBrowserLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                if (result.getResultCode() == RESULT_OK && result.getData() != null) {
                    Intent data = result.getData();
                    ArrayList<String> paths = data.getStringArrayListExtra(
                            LocalMediaBrowserActivity.EXTRA_SELECTED_PATHS);
                    String filterName = data.getStringExtra(LocalMediaBrowserActivity.EXTRA_QUEUE_FILTER);
                    QueueMediaFilter filter = QueueMediaFilter.fromId(filterName);
                    int startIndex = data.getIntExtra(LocalMediaBrowserActivity.EXTRA_START_INDEX, 0);
                    boolean replaceQueue = data.getBooleanExtra(LocalMediaBrowserActivity.EXTRA_REPLACE_QUEUE, false);
                    boolean startImmediately = data.getBooleanExtra(LocalMediaBrowserActivity.EXTRA_START_IMMEDIATELY, false);
                    if (paths != null && !paths.isEmpty()) {
                        handleLocalBrowserSelection(paths, filter, startIndex, replaceQueue, startImmediately);
                    }
                }
            });

    private final ActivityResultLauncher<String> readStoragePermissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
                if (granted) {
                    openLocalBrowser();
                } else {
                    showAllFilesPermissionDialog();
                }
            });

    private final ActivityResultLauncher<String> notificationPermissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
                // Notification permission prompt handled; service remains functional either way.
            });

    private final ServiceConnection serviceConnection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            CastService.LocalBinder binder = (CastService.LocalBinder) service;
            castService = binder.getService();
            serviceBound = true;
            castService.addObserver(MainActivity.this);

            if (!pendingQueue.isEmpty()) {
                if (castService.getQueue().isEmpty()) {
                    castService.setQueue(pendingQueue, Math.max(0, pendingQueueIndex), activeMainFilter);
                } else {
                    castService.appendToQueue(pendingQueue);
                }
            } else if (!castService.getQueue().isEmpty()) {
                activeMainFilter = castService.getActiveQueueFilter();
                rawSourceItems.clear();
                rawSourceItems.addAll(castService.getQueue());
                pendingQueue = castService.getQueue();
                pendingQueueIndex = castService.getCurrentQueueIndex();
                pendingMediaItem = castService.getCurrentMediaItem();
                renderMediaItem(pendingMediaItem);
                renderFilterBar();
                renderQueueList(pendingQueue, pendingQueueIndex);
            } else if (pendingMediaItem != null) {
                castService.setQueue(Collections.singletonList(pendingMediaItem), 0, activeMainFilter);
            } else if (castService.getCurrentMediaItem() != null) {
                pendingMediaItem = castService.getCurrentMediaItem();
                renderMediaItem(pendingMediaItem);
            }

            switchAutoNext.setChecked(castService.isAutoAdvanceEnabled());

            if (castService.getSelectedDlnaDevice() != null) {
                selectedDevice = castService.getSelectedDlnaDevice();
                addOrUpdateDevice(selectedDevice);
            }

            castService.setSelectedMode(selectedMode);
            if (selectedMode == CastMode.DLNA_PUSH || selectedMode == CastMode.WEB_RECEIVER) {
                castService.ensureHttpServerStarted();
            }
            renderHistoryList(getActiveHistoryStore().getRecent(5));
            refreshNetworkAndServerStatus();
            refreshMiracastUi();
            updateMiniPlayer(latestPlaybackState);
            maybeAutoDetectDlnaTv();
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            serviceBound = false;
            castService = null;
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        configureSystemBarIcons();

        prefs = new CastPrefs(this);
        fallbackHistoryStore = new PlaybackHistoryStore(this);
        selectedMode = prefs.getLastWorkingMode();
        activeMainFilter = prefs.getQueueMediaFilter();

        bindViews();
        applyWindowInsets();
        wireListeners();
        selectMode(selectedMode);
        renderFilterBar();
        renderHistoryList(fallbackHistoryStore.getRecent(5));

        String savedIp = prefs.getLastTvIp();
        if (!savedIp.isEmpty() && etManualIp != null) {
            etManualIp.setText(savedIp);
        }

        requestPostNotificationsIfNeeded();
        handleIncomingIntent(getIntent());
        bindCastService();
    }

    private void configureSystemBarIcons() {
        WindowInsetsControllerCompat insetsController =
                WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        if (insetsController != null) {
            boolean isNight = (getResources().getConfiguration().uiMode
                    & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
            insetsController.setAppearanceLightStatusBars(!isNight);
            insetsController.setAppearanceLightNavigationBars(!isNight);
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIncomingIntent(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        isActivityResumed = true;
        activeMainFilter = prefs.getQueueMediaFilter();
        if (pendingOpenBrowserAfterGrant && StoragePermissionHelper.hasAllFilesAccess(this)) {
            pendingOpenBrowserAfterGrant = false;
            openLocalBrowser();
        }
        updateBatteryBannerVisibility();
        refreshNetworkAndServerStatus();
        refreshMiracastUi();
        renderFilterBar();
        renderHistoryList(getActiveHistoryStore().getRecent(5));
        if (!pendingQueue.isEmpty()) {
            renderQueueList(pendingQueue, pendingQueueIndex);
        }
        maybeAutoDetectDlnaTv();
        uiHandler.removeCallbacks(statsTicker);
        uiHandler.post(statsTicker);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            refreshNetworkAndServerStatus();
            refreshMiracastUi();
            maybeAutoDetectDlnaTv();
        }
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (castService != null
                    && latestPlaybackState != null
                    && latestPlaybackState.isActive()
                    && (latestPlaybackState.getMode() == CastMode.DLNA_PUSH
                    || latestPlaybackState.getMode() == CastMode.WEB_RECEIVER)
                    && latestPlaybackState.getVolumePercent() >= 0) {
                int currentVol = latestPlaybackState.getVolumePercent();
                int delta = (keyCode == KeyEvent.KEYCODE_VOLUME_UP) ? 5 : -5;
                int nextVol = Math.max(0, Math.min(100, currentVol + delta));
                lastHardwareVolumeKeyMs = SystemClock.elapsedRealtime();
                latestPlaybackState = latestPlaybackState.withVolumePercent(nextVol);
                castService.setVolume(nextVol);
                return true;
            }
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    protected void onPause() {
        isActivityResumed = false;
        super.onPause();
        uiHandler.removeCallbacks(statsTicker);
    }

    @Override
    protected void onDestroy() {
        if (serviceBound && castService != null) {
            castService.removeObserver(this);
            unbindService(serviceConnection);
            serviceBound = false;
        }
        ioExecutor.shutdownNow();
        super.onDestroy();
    }

    private PlaybackHistoryStore getActiveHistoryStore() {
        return castService != null ? castService.getHistoryStore() : fallbackHistoryStore;
    }

    private void bindViews() {
        layoutMainRoot = findViewById(R.id.layoutMainRoot);
        scrollMainRoot = findViewById(R.id.scrollMainRoot);
        layoutTopBar = findViewById(R.id.layoutTopBar);
        chipHotspotIp = findViewById(R.id.chipHotspotIp);
        cardBatteryBanner = findViewById(R.id.cardBatteryBanner);
        btnDismissBattery = findViewById(R.id.btnDismissBattery);
        btnAllowBattery = findViewById(R.id.btnAllowBattery);

        cardContinueWatching = findViewById(R.id.cardContinueWatching);
        llRecentList = findViewById(R.id.llRecentList);

        btnBrowseStorage = findViewById(R.id.btnBrowseStorage);
        btnAddFilesSaf = findViewById(R.id.btnAddFilesSaf);
        progressFolderScan = findViewById(R.id.progressFolderScan);
        tvFileName = findViewById(R.id.tvFileName);
        tvFileSize = findViewById(R.id.tvFileSize);
        chipMime = findViewById(R.id.chipMime);
        layoutMainFilterBar = findViewById(R.id.layoutMainFilterBar);
        chipGroupMainFilter = findViewById(R.id.chipGroupMainFilter);
        chipMainFilterAll = findViewById(R.id.chipMainFilterAll);
        chipMainFilterVideos = findViewById(R.id.chipMainFilterVideos);
        chipMainFilterAudio = findViewById(R.id.chipMainFilterAudio);
        chipMainFilterPhotos = findViewById(R.id.chipMainFilterPhotos);
        tvMainFilterZeroWarning = findViewById(R.id.tvMainFilterZeroWarning);
        layoutQueueSection = findViewById(R.id.layoutQueueSection);
        tvQueueHeader = findViewById(R.id.tvQueueHeader);
        switchAutoNext = findViewById(R.id.switchAutoNext);
        btnClearQueue = findViewById(R.id.btnClearQueue);
        scrollQueueContainer = findViewById(R.id.scrollQueueContainer);
        llQueueList = findViewById(R.id.llQueueList);

        cardModeDlna = findViewById(R.id.cardModeDlna);
        cardModeWeb = findViewById(R.id.cardModeWeb);
        cardModeMiracast = findViewById(R.id.cardModeMiracast);

        layoutTargetDlna = findViewById(R.id.layoutTargetDlna);
        layoutTargetWeb = findViewById(R.id.layoutTargetWeb);
        layoutTargetMiracast = findViewById(R.id.layoutTargetMiracast);

        btnScanTvs = findViewById(R.id.btnScanTvs);
        progressScan = findViewById(R.id.progressScan);
        etManualIp = findViewById(R.id.etManualIp);
        btnConnectManualIp = findViewById(R.id.btnConnectManualIp);
        tvDlnaHint = findViewById(R.id.tvDlnaHint);
        llDeviceList = findViewById(R.id.llDeviceList);
        btnCastDlna = findViewById(R.id.btnCastDlna);

        tvWebUrl = findViewById(R.id.tvWebUrl);
        chipWebClientStatus = findViewById(R.id.chipWebClientStatus);
        btnCopyWebUrl = findViewById(R.id.btnCopyWebUrl);
        btnStartWeb = findViewById(R.id.btnStartWeb);

        tvMiracastDisplayStatus = findViewById(R.id.tvMiracastDisplayStatus);
        btnWirelessSettings = findViewById(R.id.btnWirelessSettings);
        btnGrantOverlay = findViewById(R.id.btnGrantOverlay);
        btnStartMiracast = findViewById(R.id.btnStartMiracast);

        cardMiniPlayer = findViewById(R.id.cardMiniPlayer);
        layoutMiniPlayerContent = findViewById(R.id.layoutMiniPlayerContent);
        ivMiniTypeIcon = findViewById(R.id.ivMiniTypeIcon);
        tvMiniTitle = findViewById(R.id.tvMiniTitle);
        tvMiniSubtitle = findViewById(R.id.tvMiniSubtitle);
        btnMiniPlayPause = findViewById(R.id.btnMiniPlayPause);
        btnMiniStop = findViewById(R.id.btnMiniStop);
    }

    private void applyWindowInsets() {
        if (layoutMainRoot == null || scrollMainRoot == null || layoutTopBar == null) {
            return;
        }
        scrollBaseLeft = scrollMainRoot.getPaddingLeft();
        scrollBaseTop = scrollMainRoot.getPaddingTop();
        scrollBaseRight = scrollMainRoot.getPaddingRight();
        scrollBaseBottom = scrollMainRoot.getPaddingBottom();

        topBaseLeft = layoutTopBar.getPaddingLeft();
        topBaseTop = layoutTopBar.getPaddingTop();
        topBaseRight = layoutTopBar.getPaddingRight();
        topBaseBottom = layoutTopBar.getPaddingBottom();

        if (layoutMiniPlayerContent != null) {
            miniBaseLeft = layoutMiniPlayerContent.getPaddingLeft();
            miniBaseTop = layoutMiniPlayerContent.getPaddingTop();
            miniBaseRight = layoutMiniPlayerContent.getPaddingRight();
            miniBaseBottom = layoutMiniPlayerContent.getPaddingBottom();
        }

        ViewCompat.setOnApplyWindowInsetsListener(layoutMainRoot, (v, windowInsets) -> {
            lastSystemInsets = windowInsets.getInsets(
                    WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            reapplyDynamicInsets();
            return WindowInsetsCompat.CONSUMED;
        });
        ViewCompat.requestApplyInsets(layoutMainRoot);
    }

    private void reapplyDynamicInsets() {
        if (layoutTopBar == null || scrollMainRoot == null) {
            return;
        }
        boolean miniVisible = cardMiniPlayer != null && cardMiniPlayer.getVisibility() == View.VISIBLE;
        layoutTopBar.setPadding(
                topBaseLeft,
                topBaseTop + lastSystemInsets.top,
                topBaseRight,
                topBaseBottom);
        scrollMainRoot.setPadding(
                scrollBaseLeft + lastSystemInsets.left,
                scrollBaseTop,
                scrollBaseRight + lastSystemInsets.right,
                scrollBaseBottom + (miniVisible ? 0 : lastSystemInsets.bottom));
        if (layoutMiniPlayerContent != null) {
            layoutMiniPlayerContent.setPadding(
                    miniBaseLeft + lastSystemInsets.left,
                    miniBaseTop,
                    miniBaseRight + lastSystemInsets.right,
                    miniBaseBottom + lastSystemInsets.bottom);
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private void wireListeners() {
        chipHotspotIp.setOnClickListener(v -> {
            if (castService != null && (selectedMode == CastMode.DLNA_PUSH || selectedMode == CastMode.WEB_RECEIVER)) {
                castService.ensureHttpServerStarted();
            }
            refreshNetworkAndServerStatus();
        });

        btnDismissBattery.setOnClickListener(v -> {
            batteryBannerDismissed = true;
            cardBatteryBanner.setVisibility(View.GONE);
        });

        btnAllowBattery.setOnClickListener(v -> requestIgnoreBatteryOptimizations());

        btnBrowseStorage.setOnClickListener(v -> onBrowseStorageClicked());
        btnAddFilesSaf.setOnClickListener(v -> openSafFilePicker());

        chipGroupMainFilter.setOnCheckedStateChangeListener((group, checkedIds) -> {
            if (suppressFilterCallback || checkedIds.isEmpty()) {
                return;
            }
            int id = checkedIds.get(0);
            QueueMediaFilter nextFilter = QueueMediaFilter.ALL;
            if (id == R.id.chipMainFilterVideos) {
                nextFilter = QueueMediaFilter.VIDEOS_ONLY;
            } else if (id == R.id.chipMainFilterAudio) {
                nextFilter = QueueMediaFilter.AUDIO_ONLY;
            } else if (id == R.id.chipMainFilterPhotos) {
                nextFilter = QueueMediaFilter.PHOTOS_ONLY;
            }
            if (nextFilter != activeMainFilter) {
                activeMainFilter = nextFilter;
                prefs.setQueueMediaFilter(activeMainFilter);
                onMainFilterChanged();
            }
        });

        switchAutoNext.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (castService != null) {
                castService.setAutoAdvanceEnabled(isChecked);
            }
        });
        btnClearQueue.setOnClickListener(v -> clearQueueFromUi());

        scrollQueueContainer.setOnTouchListener((v, event) -> {
            if (event.getAction() == MotionEvent.ACTION_DOWN || event.getAction() == MotionEvent.ACTION_MOVE) {
                if (v.canScrollVertically(1) || v.canScrollVertically(-1)) {
                    v.getParent().requestDisallowInterceptTouchEvent(true);
                }
            }
            return false;
        });

        cardModeDlna.setOnClickListener(v -> selectMode(CastMode.DLNA_PUSH));
        cardModeWeb.setOnClickListener(v -> selectMode(CastMode.WEB_RECEIVER));
        cardModeMiracast.setOnClickListener(v -> selectMode(CastMode.MIRACAST_SPLIT));

        btnScanTvs.setOnClickListener(v -> startDlnaScan());
        btnConnectManualIp.setOnClickListener(v -> probeManualTvIp());
        btnCastDlna.setOnClickListener(v -> startCasting());

        btnCopyWebUrl.setOnClickListener(v -> copyWebUrl());
        btnStartWeb.setOnClickListener(v -> startCasting());

        btnWirelessSettings.setOnClickListener(v -> openWirelessDisplaySettings());
        btnGrantOverlay.setOnClickListener(v -> openOverlayPermissionSettings());
        btnStartMiracast.setOnClickListener(v -> startCasting());

        cardMiniPlayer.setOnClickListener(v -> openNowPlayingActivity());
        btnMiniPlayPause.setOnClickListener(v -> {
            if (castService != null) {
                castService.togglePlayPause();
            }
        });
        btnMiniStop.setOnClickListener(v -> {
            if (castService != null) {
                castService.stopCast();
            }
        });
    }

    private void onMainFilterChanged() {
        if (latestPlaybackState != null && latestPlaybackState.isActive()) {
            renderFilterBar();
            return;
        }
        List<MediaItem> filtered = activeMainFilter.filter(rawSourceItems);
        pendingQueue = new ArrayList<>(filtered);
        pendingQueueIndex = filtered.isEmpty() ? -1 : 0;
        pendingMediaItem = filtered.isEmpty() ? null : filtered.get(0);
        if (castService != null) {
            castService.setQueue(filtered, 0, activeMainFilter);
        }
        renderMediaItem(pendingMediaItem);
        renderFilterBar();
        renderQueueList(pendingQueue, pendingQueueIndex);
    }

    private void renderFilterBar() {
        if (layoutMainFilterBar == null) {
            return;
        }
        List<MediaItem> source = !rawSourceItems.isEmpty() ? rawSourceItems : pendingQueue;
        if (source == null || source.isEmpty()) {
            layoutMainFilterBar.setVisibility(View.GONE);
            tvMainFilterZeroWarning.setVisibility(View.GONE);
            return;
        }
        layoutMainFilterBar.setVisibility(View.VISIBLE);

        int countAll = QueueMediaFilter.ALL.countMatching(source);
        int countVideos = QueueMediaFilter.VIDEOS_ONLY.countMatching(source);
        int countAudio = QueueMediaFilter.AUDIO_ONLY.countMatching(source);
        int countPhotos = QueueMediaFilter.PHOTOS_ONLY.countMatching(source);

        chipMainFilterAll.setText(QueueMediaFilter.ALL.formatCountLabel(countAll));
        chipMainFilterAll.setEnabled(countAll > 0);

        chipMainFilterVideos.setText(QueueMediaFilter.VIDEOS_ONLY.formatCountLabel(countVideos));
        chipMainFilterVideos.setEnabled(countVideos > 0);

        chipMainFilterAudio.setText(QueueMediaFilter.AUDIO_ONLY.formatCountLabel(countAudio));
        chipMainFilterAudio.setEnabled(countAudio > 0);

        chipMainFilterPhotos.setText(QueueMediaFilter.PHOTOS_ONLY.formatCountLabel(countPhotos));
        chipMainFilterPhotos.setEnabled(countPhotos > 0);

        suppressFilterCallback = true;
        if (activeMainFilter == QueueMediaFilter.VIDEOS_ONLY) {
            chipGroupMainFilter.check(R.id.chipMainFilterVideos);
        } else if (activeMainFilter == QueueMediaFilter.AUDIO_ONLY) {
            chipGroupMainFilter.check(R.id.chipMainFilterAudio);
        } else if (activeMainFilter == QueueMediaFilter.PHOTOS_ONLY) {
            chipGroupMainFilter.check(R.id.chipMainFilterPhotos);
        } else {
            chipGroupMainFilter.check(R.id.chipMainFilterAll);
        }
        suppressFilterCallback = false;

        int activeCount = activeMainFilter.countMatching(source);
        tvMainFilterZeroWarning.setVisibility(activeCount == 0 ? View.VISIBLE : View.GONE);
    }

    private void openNowPlayingActivity() {
        Intent intent = new Intent(this, NowPlayingActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        startActivity(intent);
    }

    private void onBrowseStorageClicked() {
        if (StoragePermissionHelper.hasAllFilesAccess(this)) {
            openLocalBrowser();
        } else {
            showAllFilesPermissionDialog();
        }
    }

    private void openLocalBrowser() {
        localBrowserLauncher.launch(new Intent(this, LocalMediaBrowserActivity.class));
    }

    private void openSafFilePicker() {
        openFilesSafLauncher.launch(new String[]{"video/*", "audio/*", "image/*"});
    }

    private void showAllFilesPermissionDialog() {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.storage_permission_title)
                .setMessage(R.string.storage_permission_body)
                .setPositiveButton(R.string.battery_allow, (dialog, which) -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        pendingOpenBrowserAfterGrant = true;
                        startActivity(StoragePermissionHelper.createAllFilesAccessIntent(this));
                    } else {
                        readStoragePermissionLauncher.launch(Manifest.permission.READ_EXTERNAL_STORAGE);
                    }
                })
                .setNegativeButton(R.string.use_system_picker, (dialog, which) -> openSafFilePicker())
                .show();
    }

    private void bindCastService() {
        Intent serviceIntent = new Intent(this, CastService.class);
        bindService(serviceIntent, serviceConnection, Context.BIND_AUTO_CREATE);
    }

    private void requestPostNotificationsIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS);
            }
        }
    }

    private void updateBatteryBannerVisibility() {
        if (batteryBannerDismissed) {
            cardBatteryBanner.setVisibility(View.GONE);
            return;
        }
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        boolean ignoring = pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        cardBatteryBanner.setVisibility(ignoring ? View.GONE : View.VISIBLE);
    }

    private void requestIgnoreBatteryOptimizations() {
        try {
            Intent intent = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
            intent.setData(Uri.parse("package:" + getPackageName()));
            startActivity(intent);
        } catch (Exception ex) {
            try {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (Exception ignored) {
            }
        }
    }

    private void handleIncomingIntent(Intent intent) {
        if (intent == null || intent.getAction() == null) {
            return;
        }
        String action = intent.getAction();
        if (Intent.ACTION_SEND_MULTIPLE.equals(action)) {
            ArrayList<Uri> uris = IntentCompat.getParcelableArrayListExtra(
                    intent, Intent.EXTRA_STREAM, Uri.class);
            if (uris != null && !uris.isEmpty()) {
                loadAndAppendMediaUris(uris);
            }
            return;
        }
        Uri uri = null;
        if (Intent.ACTION_SEND.equals(action)) {
            uri = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri.class);
        } else if (Intent.ACTION_VIEW.equals(action)) {
            uri = intent.getData();
        }
        if (uri != null) {
            loadAndAppendMediaUris(Collections.singletonList(uri));
        }
    }

    private void loadAndAppendMediaUris(List<Uri> uris) {
        if (uris == null || uris.isEmpty()) {
            return;
        }
        progressFolderScan.setVisibility(View.VISIBLE);
        ioExecutor.execute(() -> {
            List<MediaItem> items = MediaUriHelper.resolveMultipleUris(this, uris);
            runOnUiThread(() -> {
                progressFolderScan.setVisibility(View.GONE);
                if (items.isEmpty()) {
                    Toast.makeText(this, "Unable to open selected media", Toast.LENGTH_SHORT).show();
                    return;
                }
                appendLoadedItems(items);
            });
        });
    }

    private void handleLocalBrowserSelection(
            ArrayList<String> paths,
            QueueMediaFilter filter,
            int startIndex,
            boolean replaceQueue,
            boolean startImmediately) {
        if (paths == null || paths.isEmpty()) {
            return;
        }
        final QueueMediaFilter effectiveFilter = filter != null ? filter : QueueMediaFilter.ALL;
        activeMainFilter = effectiveFilter;
        prefs.setQueueMediaFilter(effectiveFilter);

        progressFolderScan.setVisibility(View.VISIBLE);
        ioExecutor.execute(() -> {
            List<MediaItem> resolved = MediaUriHelper.resolveFilePaths(paths);
            List<MediaItem> strictlyFiltered = effectiveFilter.filter(resolved);
            runOnUiThread(() -> {
                progressFolderScan.setVisibility(View.GONE);
                if (strictlyFiltered.isEmpty()) {
                    Toast.makeText(this, R.string.zero_matching_items, Toast.LENGTH_SHORT).show();
                    return;
                }
                int clampedStart = Math.max(0, Math.min(startIndex, strictlyFiltered.size() - 1));
                if (startImmediately) {
                    rawSourceItems.clear();
                    rawSourceItems.addAll(strictlyFiltered);
                    pendingQueue = new ArrayList<>(strictlyFiltered);
                    pendingQueueIndex = clampedStart;
                    pendingMediaItem = strictlyFiltered.get(clampedStart);
                    renderMediaItem(pendingMediaItem);
                    renderFilterBar();
                    renderQueueList(pendingQueue, pendingQueueIndex);
                    startFilteredPlaybackWithAutoTarget(strictlyFiltered, clampedStart, effectiveFilter);
                } else if (replaceQueue) {
                    rawSourceItems.clear();
                    rawSourceItems.addAll(strictlyFiltered);
                    pendingQueue = new ArrayList<>(strictlyFiltered);
                    pendingQueueIndex = clampedStart;
                    pendingMediaItem = strictlyFiltered.get(clampedStart);
                    if (castService != null) {
                        castService.setQueue(strictlyFiltered, clampedStart, effectiveFilter);
                    }
                    renderMediaItem(pendingMediaItem);
                    renderFilterBar();
                    renderQueueList(pendingQueue, pendingQueueIndex);
                } else {
                    appendLoadedItems(strictlyFiltered);
                }
            });
        });
    }

    private void appendLoadedItems(List<MediaItem> items) {
        if (items == null || items.isEmpty()) {
            return;
        }
        Set<String> rawUris = new HashSet<>(rawSourceItems.size());
        for (MediaItem r : rawSourceItems) {
            if (r != null && r.getVideoUri() != null) {
                rawUris.add(r.getVideoUri().toString());
            }
        }
        for (MediaItem item : items) {
            if (item != null && item.getVideoUri() != null && rawUris.add(item.getVideoUri().toString())) {
                rawSourceItems.add(item);
            }
        }

        if (castService != null) {
            int added = castService.appendToQueue(items);
            renderFilterBar();
            Toast.makeText(
                    this,
                    added > 0
                            ? getString(R.string.added_to_queue_fmt, added)
                            : getString(R.string.already_in_queue),
                    Toast.LENGTH_SHORT).show();
        } else {
            List<MediaItem> filtered = activeMainFilter.filter(items);
            Set<String> existing = new HashSet<>(pendingQueue.size());
            for (MediaItem q : pendingQueue) {
                if (q != null && q.getVideoUri() != null) {
                    existing.add(q.getVideoUri().toString());
                }
            }
            boolean wasEmpty = pendingQueue.isEmpty();
            int added = 0;
            for (MediaItem item : filtered) {
                if (item != null && item.getVideoUri() != null
                        && existing.add(item.getVideoUri().toString())) {
                    pendingQueue.add(item);
                    added++;
                }
            }
            if (wasEmpty && !pendingQueue.isEmpty()) {
                pendingQueueIndex = 0;
                pendingMediaItem = pendingQueue.get(0);
            }
            renderMediaItem(pendingMediaItem);
            renderFilterBar();
            renderQueueList(pendingQueue, pendingQueueIndex);
            Toast.makeText(
                    this,
                    added > 0
                            ? getString(R.string.added_to_queue_fmt, added)
                            : getString(R.string.already_in_queue),
                    Toast.LENGTH_SHORT).show();
        }
    }

    private void removeQueueItemAt(int index) {
        if (castService != null) {
            castService.removeQueueItem(index);
            return;
        }
        if (index < 0 || index >= pendingQueue.size()) {
            return;
        }
        MediaItem removed = pendingQueue.remove(index);
        rawSourceItems.remove(removed);
        if (pendingQueue.isEmpty()) {
            pendingQueueIndex = -1;
            pendingMediaItem = null;
        } else if (index < pendingQueueIndex) {
            pendingQueueIndex--;
        } else if (index == pendingQueueIndex) {
            if (pendingQueueIndex >= pendingQueue.size()) {
                pendingQueueIndex = pendingQueue.size() - 1;
            }
            pendingMediaItem = pendingQueue.get(pendingQueueIndex);
        }
        renderMediaItem(pendingMediaItem);
        renderFilterBar();
        renderQueueList(pendingQueue, pendingQueueIndex);
    }

    private void clearQueueFromUi() {
        rawSourceItems.clear();
        if (castService != null) {
            castService.clearQueue();
            renderFilterBar();
            return;
        }
        pendingQueue.clear();
        pendingQueueIndex = -1;
        pendingMediaItem = null;
        renderMediaItem(null);
        renderFilterBar();
        renderQueueList(pendingQueue, pendingQueueIndex);
    }

    private void renderMediaItem(MediaItem item) {
        if (item == null) {
            tvFileName.setText(R.string.no_video_selected);
            tvFileSize.setText(R.string.no_video_hint);
            chipMime.setVisibility(View.GONE);
            return;
        }
        tvFileName.setText(item.getDisplayName());
        tvFileSize.setText(MediaUriHelper.formatFileSize(item.getFileSizeBytes()));
        chipMime.setText(item.getMimeType());
        chipMime.setVisibility(View.VISIBLE);
    }

    private void renderHistoryList(List<HistoryEntry> recent) {
        if (cardContinueWatching == null || llRecentList == null) {
            return;
        }
        llRecentList.removeAllViews();
        if (recent == null || recent.isEmpty()) {
            cardContinueWatching.setVisibility(View.GONE);
            return;
        }
        cardContinueWatching.setVisibility(View.VISIBLE);
        LayoutInflater inflater = LayoutInflater.from(this);
        for (HistoryEntry entry : recent) {
            View row = inflater.inflate(R.layout.item_history_entry, llRecentList, false);
            MaterialCardView card = row.findViewById(R.id.cardHistoryEntry);
            TextView tvTitle = row.findViewById(R.id.tvHistoryTitle);
            TextView tvProgress = row.findViewById(R.id.tvHistoryProgress);
            LinearProgressIndicator progressBar = row.findViewById(R.id.progressHistory);
            MaterialButton btnStartOver = row.findViewById(R.id.btnHistoryStartOver);

            tvTitle.setText(entry.getDisplayName());
            if (entry.hasResumePosition()) {
                String posStr = MediaUriHelper.formatCompactDuration(entry.getPositionMs());
                if (entry.getDurationMs() > 0L) {
                    String durStr = MediaUriHelper.formatCompactDuration(entry.getDurationMs());
                    tvProgress.setText(getString(R.string.resume_progress_fmt, posStr, durStr));
                } else {
                    tvProgress.setText(getString(R.string.resume_short_fmt, posStr));
                }
                progressBar.setProgress(entry.getProgressPercent());
                btnStartOver.setVisibility(View.VISIBLE);
            } else if (entry.isWatched()) {
                tvProgress.setText(R.string.watched_label);
                progressBar.setProgress(100);
                btnStartOver.setVisibility(View.GONE);
            } else {
                tvProgress.setText(R.string.recently_played_label);
                progressBar.setProgress(0);
                btnStartOver.setVisibility(View.GONE);
            }

            card.setOnClickListener(v -> triggerHistoryCast(entry, true));
            btnStartOver.setOnClickListener(v -> triggerHistoryCast(entry, false));
            llRecentList.addView(row);
        }
    }

    private void triggerHistoryCast(HistoryEntry entry, boolean resumeFromSaved) {
        if (entry == null || entry.getUriString().isEmpty()) {
            Toast.makeText(this, R.string.recent_file_unavailable, Toast.LENGTH_SHORT).show();
            return;
        }
        ioExecutor.execute(() -> {
            Uri uri = Uri.parse(entry.getUriString());
            boolean readable = MediaUriHelper.canReadUri(this, uri);
            runOnUiThread(() -> {
                if (!readable) {
                    Toast.makeText(MainActivity.this, R.string.recent_file_unavailable, Toast.LENGTH_SHORT).show();
                    return;
                }
                if (castService != null) {
                    castService.setSelectedMode(selectedMode);
                    if (selectedMode == CastMode.DLNA_PUSH && selectedDevice != null) {
                        castService.setSelectedDlnaDevice(selectedDevice);
                    }
                    castService.playHistoryEntry(entry, resumeFromSaved);
                }
            });
        });
    }

    private void renderQueueList(List<MediaItem> queue, int currentIndex) {
        if (layoutQueueSection == null || llQueueList == null) {
            return;
        }
        llQueueList.removeAllViews();
        if (queue == null || queue.isEmpty()) {
            layoutQueueSection.setVisibility(View.GONE);
            return;
        }
        layoutQueueSection.setVisibility(View.VISIBLE);
        tvQueueHeader.setText(queue.size() == 1
                ? getString(R.string.queue_single_fmt)
                : getString(R.string.queue_count_fmt, queue.size()));

        ViewGroup.LayoutParams lp = scrollQueueContainer.getLayoutParams();
        if (lp != null) {
            lp.height = queue.size() > 4 ? dpToPx(240) : ViewGroup.LayoutParams.WRAP_CONTENT;
            scrollQueueContainer.setLayoutParams(lp);
        }

        PlaybackHistoryStore store = getActiveHistoryStore();
        LayoutInflater inflater = LayoutInflater.from(this);
        for (int i = 0; i < queue.size(); i++) {
            final int idx = i;
            MediaItem item = queue.get(i);
            View row = inflater.inflate(R.layout.item_queue_entry, llQueueList, false);
            MaterialCardView card = row.findViewById(R.id.cardQueueEntry);
            ImageView ivTypeIcon = row.findViewById(R.id.ivQueueTypeIcon);
            TextView tvIndex = row.findViewById(R.id.tvQueueIndex);
            TextView tvTitle = row.findViewById(R.id.tvQueueTitle);
            View layoutBadges = row.findViewById(R.id.layoutQueueBadges);
            TextView tvPlayingBadge = row.findViewById(R.id.tvQueuePlayingBadge);
            TextView tvResumeBadge = row.findViewById(R.id.tvQueueResumeBadge);
            MaterialButton btnStartOver = row.findViewById(R.id.btnQueueStartOver);
            MaterialButton btnRemove = row.findViewById(R.id.btnQueueRemove);

            if (item.getMediaType() == MediaType.AUDIO) {
                ivTypeIcon.setImageResource(R.drawable.ic_music);
            } else if (item.getMediaType() == MediaType.IMAGE) {
                ivTypeIcon.setImageResource(R.drawable.ic_photo);
            } else {
                ivTypeIcon.setImageResource(R.drawable.ic_movie);
            }

            tvIndex.setText((i + 1) + ".");
            tvTitle.setText(item.getDisplayName());

            boolean isCurrent = (i == currentIndex);
            styleModeCard(card, isCurrent);

            HistoryEntry hist = item.isSeekable() ? store.findEntry(item) : null;
            boolean hasResume = item.isSeekable() && hist != null && hist.hasResumePosition();

            tvPlayingBadge.setVisibility(isCurrent ? View.VISIBLE : View.GONE);
            if (hasResume) {
                tvResumeBadge.setText(getString(
                        R.string.resume_short_fmt,
                        MediaUriHelper.formatCompactDuration(hist.getPositionMs())));
                tvResumeBadge.setVisibility(View.VISIBLE);
                btnStartOver.setVisibility(View.VISIBLE);
            } else {
                tvResumeBadge.setVisibility(View.GONE);
                btnStartOver.setVisibility(View.GONE);
            }
            layoutBadges.setVisibility((isCurrent || hasResume) ? View.VISIBLE : View.GONE);

            card.setOnClickListener(v -> playQueueIndexWithAutoTarget(idx, true));
            btnStartOver.setOnClickListener(v -> playQueueIndexWithAutoTarget(idx, false));
            btnRemove.setOnClickListener(v -> removeQueueItemAt(idx));
            llQueueList.addView(row);
        }
    }

    private int dpToPx(int dp) {
        return Math.round(dp * getResources().getDisplayMetrics().density);
    }

    private void selectMode(CastMode mode) {
        selectedMode = mode;
        prefs.setLastWorkingMode(mode);

        styleModeCard(cardModeDlna, mode == CastMode.DLNA_PUSH);
        styleModeCard(cardModeWeb, mode == CastMode.WEB_RECEIVER);
        styleModeCard(cardModeMiracast, mode == CastMode.MIRACAST_SPLIT);

        layoutTargetDlna.setVisibility(mode == CastMode.DLNA_PUSH ? View.VISIBLE : View.GONE);
        layoutTargetWeb.setVisibility(mode == CastMode.WEB_RECEIVER ? View.VISIBLE : View.GONE);
        layoutTargetMiracast.setVisibility(mode == CastMode.MIRACAST_SPLIT ? View.VISIBLE : View.GONE);

        if (castService != null) {
            castService.setSelectedMode(mode);
        }
        refreshNetworkAndServerStatus();
        refreshMiracastUi();
        if (mode == CastMode.DLNA_PUSH) {
            maybeAutoDetectDlnaTv();
        }
    }

    private void styleModeCard(MaterialCardView card, boolean selected) {
        int primary = MaterialColors.getColor(card, com.google.android.material.R.attr.colorPrimary, Color.BLUE);
        int primaryContainer = MaterialColors.getColor(
                card, com.google.android.material.R.attr.colorPrimaryContainer, Color.LTGRAY);
        int outline = MaterialColors.getColor(
                card, com.google.android.material.R.attr.colorOutlineVariant, Color.GRAY);
        int surface = MaterialColors.getColor(
                card, com.google.android.material.R.attr.colorSurface, Color.WHITE);

        float density = getResources().getDisplayMetrics().density;
        card.setStrokeWidth(Math.round((selected ? 2f : 1f) * density));
        card.setStrokeColor(selected ? primary : outline);
        card.setCardBackgroundColor(selected ? primaryContainer : surface);
    }

    private void maybeAutoDetectDlnaTv() {
        if (castService == null || selectedMode != CastMode.DLNA_PUSH) {
            return;
        }
        if (selectedDevice != null || castService.getSelectedDlnaDevice() != null) {
            return;
        }
        if (autoScanTriggered || castService.getDlnaDiscovery().isScanning()) {
            return;
        }
        if (NetworkUtils.getBestLocalIp() == null) {
            return;
        }
        autoScanTriggered = true;
        startDlnaScan();
    }

    private void startDlnaScan() {
        if (castService == null) return;
        progressScan.setVisibility(View.VISIBLE);
        tvDlnaHint.setText(R.string.dlna_scanning);
        String manualOrSaved = etManualIp.getText() != null
                ? etManualIp.getText().toString().trim()
                : prefs.getLastTvIp();

        castService.startDlnaScan(manualOrSaved, new DlnaDiscovery.DiscoveryListener() {
            @Override
            public void onDeviceFound(DlnaDevice device) {
                runOnUiThread(() -> addOrUpdateDevice(device));
            }

            @Override
            public void onScanFinished() {
                runOnUiThread(() -> {
                    progressScan.setVisibility(View.GONE);
                    if (discoveredDevices.isEmpty()) {
                        tvDlnaHint.setText(R.string.dlna_no_devices);
                        tvDlnaHint.setVisibility(View.VISIBLE);
                    } else {
                        tvDlnaHint.setVisibility(View.GONE);
                    }
                });
            }

            @Override
            public void onScanError(String message) {
                runOnUiThread(() -> {
                    progressScan.setVisibility(View.GONE);
                    Toast.makeText(MainActivity.this, message, Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    private void probeManualTvIp() {
        if (castService == null) return;
        String input = etManualIp.getText() != null ? etManualIp.getText().toString().trim() : "";
        if (input.isEmpty()) {
            Toast.makeText(this, "Enter TV IP address first", Toast.LENGTH_SHORT).show();
            return;
        }
        prefs.setLastTvIp(input);
        progressScan.setVisibility(View.VISIBLE);
        castService.getDlnaDiscovery().probeSingleTarget(input, new DlnaDiscovery.DiscoveryListener() {
            @Override
            public void onDeviceFound(DlnaDevice device) {
                runOnUiThread(() -> {
                    addOrUpdateDevice(device);
                    selectDlnaDevice(device);
                });
            }

            @Override
            public void onScanFinished() {
                runOnUiThread(() -> progressScan.setVisibility(View.GONE));
            }

            @Override
            public void onScanError(String message) {
                runOnUiThread(() -> {
                    progressScan.setVisibility(View.GONE);
                    Toast.makeText(MainActivity.this, message, Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    private void addOrUpdateDevice(DlnaDevice device) {
        if (device == null) return;
        for (int i = 0; i < discoveredDevices.size(); i++) {
            if (discoveredDevices.get(i).getDedupeKey().equals(device.getDedupeKey())) {
                discoveredDevices.set(i, device);
                renderDeviceList();
                return;
            }
        }
        discoveredDevices.add(device);
        String savedIp = prefs.getLastTvIp();
        if (selectedDevice == null || (!savedIp.isEmpty() && savedIp.equals(device.getIp()))) {
            selectDlnaDevice(device);
        } else {
            renderDeviceList();
        }
    }

    private void selectDlnaDevice(DlnaDevice device) {
        selectedDevice = device;
        if (castService != null) {
            castService.setSelectedDlnaDevice(device);
        }
        if (device != null && !device.getIp().isEmpty()) {
            etManualIp.setText(device.getIp());
            prefs.setLastTvIp(device.getIp());
        }
        renderDeviceList();
    }

    private void renderDeviceList() {
        llDeviceList.removeAllViews();
        if (discoveredDevices.isEmpty()) {
            tvDlnaHint.setVisibility(View.VISIBLE);
            return;
        }
        tvDlnaHint.setVisibility(View.GONE);

        LayoutInflater inflater = LayoutInflater.from(this);
        for (DlnaDevice device : discoveredDevices) {
            View row = inflater.inflate(R.layout.item_dlna_device, llDeviceList, false);
            MaterialCardView card = row.findViewById(R.id.cardDlnaDevice);
            TextView tvName = row.findViewById(R.id.tvDeviceName);
            TextView tvAddr = row.findViewById(R.id.tvDeviceAddress);
            TextView tvBadge = row.findViewById(R.id.tvDeviceSelectedBadge);

            tvName.setText(device.getFriendlyName());
            String mfg = device.getManufacturer().isEmpty() ? "" : " · " + device.getManufacturer();
            tvAddr.setText(device.getIp() + ":" + device.getPort() + mfg);

            boolean isSelected = selectedDevice != null
                    && selectedDevice.getDedupeKey().equals(device.getDedupeKey());
            tvBadge.setVisibility(isSelected ? View.VISIBLE : View.GONE);
            styleModeCard(card, isSelected);

            card.setOnClickListener(v -> selectDlnaDevice(device));
            llDeviceList.addView(row);
        }
    }

    private void startFilteredPlaybackWithAutoTarget(
            List<MediaItem> filteredItems,
            int startIndex,
            QueueMediaFilter filter) {
        if (castService == null) return;
        if (filteredItems == null || filteredItems.isEmpty()) {
            Toast.makeText(this, R.string.zero_matching_items, Toast.LENGTH_SHORT).show();
            return;
        }
        MediaItem startItem = filteredItems.get(Math.max(0, Math.min(startIndex, filteredItems.size() - 1)));
        if (selectedMode == CastMode.DLNA_PUSH && selectedDevice == null) {
            String manualIp = etManualIp.getText() != null ? etManualIp.getText().toString().trim() : "";
            if (manualIp.isEmpty()) {
                manualIp = prefs.getLastTvIp();
            }
            if (!manualIp.isEmpty()) {
                prefs.setLastTvIp(manualIp);
                progressScan.setVisibility(View.VISIBLE);
                castService.getDlnaDiscovery().probeSingleTarget(manualIp, new DlnaDiscovery.DiscoveryListener() {
                    @Override
                    public void onDeviceFound(DlnaDevice device) {
                        runOnUiThread(() -> {
                            addOrUpdateDevice(device);
                            selectDlnaDevice(device);
                            startFilteredPlaybackWithAutoTarget(filteredItems, startIndex, filter);
                        });
                    }

                    @Override
                    public void onScanFinished() {
                        runOnUiThread(() -> progressScan.setVisibility(View.GONE));
                    }

                    @Override
                    public void onScanError(String message) {
                        runOnUiThread(() -> {
                            progressScan.setVisibility(View.GONE);
                            Toast.makeText(MainActivity.this, message, Toast.LENGTH_SHORT).show();
                        });
                    }
                });
                return;
            }
        }

        castService.setSelectedMode(selectedMode);
        if (selectedMode == CastMode.DLNA_PUSH) {
            castService.setSelectedDlnaDevice(selectedDevice);
        }
        String err = castService.playFilteredQueue(filteredItems, startItem, filter, true);
        if (err != null) {
            castService.setQueue(filteredItems, startIndex, filter);
            Toast.makeText(this, err, Toast.LENGTH_SHORT).show();
        }
    }

    private void startCasting() {
        if (castService == null) return;
        if (!rawSourceItems.isEmpty() && pendingQueue.isEmpty()) {
            Toast.makeText(this, R.string.zero_matching_items, Toast.LENGTH_SHORT).show();
            return;
        }
        if (pendingMediaItem == null && pendingQueue.isEmpty()) {
            Toast.makeText(this, R.string.pick_video_first, Toast.LENGTH_SHORT).show();
            return;
        }
        int idx = pendingQueueIndex >= 0 ? pendingQueueIndex : 0;
        playQueueIndexWithAutoTarget(idx, true);
    }

    private void playQueueIndexWithAutoTarget(int index, boolean resumeFromSaved) {
        if (castService == null) return;
        if (selectedMode == CastMode.DLNA_PUSH && selectedDevice == null) {
            String manualIp = etManualIp.getText() != null ? etManualIp.getText().toString().trim() : "";
            if (manualIp.isEmpty()) {
                manualIp = prefs.getLastTvIp();
            }
            if (!manualIp.isEmpty()) {
                prefs.setLastTvIp(manualIp);
                progressScan.setVisibility(View.VISIBLE);
                castService.getDlnaDiscovery().probeSingleTarget(manualIp, new DlnaDiscovery.DiscoveryListener() {
                    @Override
                    public void onDeviceFound(DlnaDevice device) {
                        runOnUiThread(() -> {
                            addOrUpdateDevice(device);
                            selectDlnaDevice(device);
                            playQueueIndexWithAutoTarget(index, resumeFromSaved);
                        });
                    }

                    @Override
                    public void onScanFinished() {
                        runOnUiThread(() -> progressScan.setVisibility(View.GONE));
                    }

                    @Override
                    public void onScanError(String message) {
                        runOnUiThread(() -> {
                            progressScan.setVisibility(View.GONE);
                            Toast.makeText(MainActivity.this, message, Toast.LENGTH_SHORT).show();
                        });
                    }
                });
                return;
            }
        }

        if (castService.getQueue().isEmpty() && !pendingQueue.isEmpty()) {
            castService.setQueue(pendingQueue, index, activeMainFilter);
        } else if (castService.getQueue().isEmpty() && pendingMediaItem != null) {
            castService.setQueue(Collections.singletonList(pendingMediaItem), 0, activeMainFilter);
        }
        castService.setSelectedMode(selectedMode);
        if (selectedMode == CastMode.DLNA_PUSH) {
            castService.setSelectedDlnaDevice(selectedDevice);
        }

        String err = castService.playQueueIndex(index, resumeFromSaved);
        if (err != null) {
            Toast.makeText(this, err, Toast.LENGTH_SHORT).show();
        }
    }

    private void copyWebUrl() {
        String url = tvWebUrl.getText().toString();
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("LanTvCast TV URL", url));
            Toast.makeText(this, R.string.url_copied, Toast.LENGTH_SHORT).show();
        }
    }

    private void openWirelessDisplaySettings() {
        try {
            startActivity(new Intent(Settings.ACTION_CAST_SETTINGS));
        } catch (Exception ex) {
            try {
                startActivity(new Intent(Settings.ACTION_WIFI_SETTINGS));
            } catch (Exception ignored) {
            }
        }
    }

    private void openOverlayPermissionSettings() {
        try {
            Intent intent = new Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName()));
            startActivity(intent);
        } catch (Exception ignored) {
        }
    }

    private void refreshNetworkAndServerStatus() {
        String ip = NetworkUtils.getBestLocalIp();
        int port = castService != null ? castService.getHttpPort() : prefs.getPreferredPort();

        if (ip == null || ip.isEmpty()) {
            chipHotspotIp.setText(R.string.ip_not_found);
            tvWebUrl.setText("http://<Hotspot-IP>:" + port + "/tv");
        } else {
            chipHotspotIp.setText(ip + ":" + port);
            tvWebUrl.setText("http://" + ip + ":" + port + "/tv");
            maybeAutoDetectDlnaTv();
        }

        if (castService != null) {
            WebReceiverState.Snapshot snap = castService.getWebReceiverState().snapshot();
            if (snap.clientConnected) {
                chipWebClientStatus.setText(R.string.web_client_connected);
                chipWebClientStatus.setChipBackgroundColorResource(R.color.status_connected_bg);
                chipWebClientStatus.setTextColor(ContextCompat.getColor(this, R.color.status_connected));
            } else {
                chipWebClientStatus.setText(R.string.web_waiting_client);
                chipWebClientStatus.setChipBackgroundColorResource(R.color.md_theme_surfaceVariant);
                chipWebClientStatus.setTextColor(ContextCompat.getColor(this, R.color.md_theme_onSurfaceVariant));
            }
        }
    }

    private void refreshMiracastUi() {
        boolean canOverlay = MiracastSplitEngine.canDrawOverlays(this);
        btnGrantOverlay.setVisibility(canOverlay ? View.GONE : View.VISIBLE);

        if (castService != null) {
            renderMiracastDisplays(castService.getMiracastDisplays());
        }
    }

    private void renderMiracastDisplays(List<Display> displays) {
        if (displays == null || displays.isEmpty()) {
            tvMiracastDisplayStatus.setText(R.string.miracast_no_display);
            return;
        }
        Display d = displays.get(0);
        String name = d.getName() != null ? d.getName() : "Wireless Display";
        Display.Mode mode = d.getMode();
        tvMiracastDisplayStatus.setText(
                name + " (" + mode.getPhysicalWidth() + "x" + mode.getPhysicalHeight() + ")");
    }

    private void updateMiniPlayer(PlaybackState state) {
        if (cardMiniPlayer == null) {
            return;
        }
        boolean wasVisible = cardMiniPlayer.getVisibility() == View.VISIBLE;
        if (state == null || !state.isActive()) {
            cardMiniPlayer.setVisibility(View.GONE);
            if (wasVisible) {
                reapplyDynamicInsets();
            }
            return;
        }

        cardMiniPlayer.setVisibility(View.VISIBLE);
        if (!wasVisible) {
            reapplyDynamicInsets();
        }

        MediaItem activeItem = castService != null && castService.getCurrentMediaItem() != null
                ? castService.getCurrentMediaItem()
                : pendingMediaItem;
        MediaType type = activeItem != null ? activeItem.getMediaType() : MediaType.VIDEO;
        if (type == MediaType.AUDIO) {
            ivMiniTypeIcon.setImageResource(R.drawable.ic_music);
        } else if (type == MediaType.IMAGE) {
            ivMiniTypeIcon.setImageResource(R.drawable.ic_photo);
        } else {
            ivMiniTypeIcon.setImageResource(R.drawable.ic_movie);
        }

        String title = activeItem != null ? activeItem.getDisplayName() : getString(R.string.app_name);
        tvMiniTitle.setText(title);
        tvMiniTitle.setSelected(true);

        String modeLabel = getModeDisplayName(state.getMode());
        String target = !state.getTargetName().isEmpty() ? state.getTargetName() : modeLabel;
        tvMiniSubtitle.setText(target.equals(modeLabel) ? modeLabel : (target + " · " + modeLabel));

        btnMiniPlayPause.setIconResource(state.isPlaying() ? R.drawable.ic_pause : R.drawable.ic_play);
    }

    private String getModeDisplayName(CastMode mode) {
        if (mode == CastMode.WEB_RECEIVER) {
            return getString(R.string.mode_web_title);
        }
        if (mode == CastMode.MIRACAST_SPLIT) {
            return getString(R.string.mode_miracast_title);
        }
        return getString(R.string.mode_dlna_title);
    }

    @Override
    public void onPlaybackStateUpdated(PlaybackState state) {
        boolean holdOptimisticVol = (SystemClock.elapsedRealtime() - lastHardwareVolumeKeyMs) < 1200L
                && state != null && state.isActive() && state.getVolumePercent() >= 0;
        if (holdOptimisticVol && latestPlaybackState != null && latestPlaybackState.getVolumePercent() >= 0) {
            latestPlaybackState = state.withVolumePercent(latestPlaybackState.getVolumePercent());
        } else {
            latestPlaybackState = state != null ? state : PlaybackState.idle(selectedMode);
        }
        updateMiniPlayer(latestPlaybackState);
    }

    @Override
    public void onSecondaryDisplaysUpdated(List<Display> displays) {
        renderMiracastDisplays(displays);
    }

    @Override
    public void onQueueUpdated(List<MediaItem> queue, int currentIndex) {
        pendingQueue = queue != null ? new ArrayList<>(queue) : new ArrayList<>();
        pendingQueueIndex = currentIndex;
        if (pendingQueue.isEmpty()) {
            pendingMediaItem = null;
            renderMediaItem(null);
        } else if (currentIndex >= 0 && currentIndex < pendingQueue.size()) {
            pendingMediaItem = pendingQueue.get(currentIndex);
            renderMediaItem(pendingMediaItem);
        }
        if (rawSourceItems.isEmpty() && !pendingQueue.isEmpty()) {
            rawSourceItems.addAll(pendingQueue);
        }
        renderFilterBar();
        renderQueueList(pendingQueue, pendingQueueIndex);
        updateMiniPlayer(latestPlaybackState);
    }

    @Override
    public void onHistoryUpdated(List<HistoryEntry> recent) {
        renderHistoryList(recent);
        if (!pendingQueue.isEmpty()) {
            renderQueueList(pendingQueue, pendingQueueIndex);
        }
    }

    @Override
    public void onDlnaDeviceAutoSelected(DlnaDevice device) {
        addOrUpdateDevice(device);
        selectDlnaDevice(device);
    }

    @Override
    public void onServiceToast(String message) {
        if (message != null && !message.isEmpty()) {
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public void onPlaybackStarted(MediaItem item) {
        if (isActivityResumed && !isFinishing() && !isDestroyed()) {
            openNowPlayingActivity();
        }
    }
}
