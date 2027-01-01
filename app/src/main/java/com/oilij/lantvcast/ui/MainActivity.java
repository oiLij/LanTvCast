package com.oilij.lantvcast.ui;

import android.Manifest;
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
import android.provider.Settings;
import android.view.Display;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.content.IntentCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.chip.Chip;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.textfield.TextInputEditText;
import com.oilij.lantvcast.R;
import com.oilij.lantvcast.engine.dlna.DlnaDiscovery;
import com.oilij.lantvcast.engine.miracast.MiracastSplitEngine;
import com.oilij.lantvcast.model.AudioTrackOption;
import com.oilij.lantvcast.model.CastMode;
import com.oilij.lantvcast.model.DlnaDevice;
import com.oilij.lantvcast.model.MediaItem;
import com.oilij.lantvcast.model.PlaybackState;
import com.oilij.lantvcast.net.NetworkUtils;
import com.oilij.lantvcast.prefs.CastPrefs;
import com.oilij.lantvcast.server.WebReceiverState;
import com.oilij.lantvcast.service.CastService;
import com.oilij.lantvcast.util.MediaUriHelper;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class MainActivity extends AppCompatActivity implements CastService.ServiceStateObserver {

    private static final long SEEK_STEP_MS = 15000L;
    private static final float[] SPEED_OPTIONS = {0.75f, 1.0f, 1.25f, 1.5f, 2.0f};
    private static final String[] SPEED_LABELS = {"0.75x", "1.0x", "1.25x", "1.5x", "2.0x"};

    private CastPrefs prefs;
    private CastService castService;
    private boolean serviceBound = false;
    private boolean batteryBannerDismissed = false;

    private CastMode selectedMode = CastMode.DLNA_PUSH;
    private MediaItem pendingMediaItem;
    private final List<DlnaDevice> discoveredDevices = new ArrayList<>();
    private DlnaDevice selectedDevice;

    private boolean isUserSeeking = false;
    private boolean isUserAdjustingVolume = false;
    private long latestDurationMs = 0L;
    private PlaybackState latestPlaybackState = PlaybackState.idle(CastMode.DLNA_PUSH);

    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private final Runnable statsTicker = new Runnable() {
        @Override
        public void run() {
            refreshNetworkAndServerStatus();
            uiHandler.postDelayed(this, 1000L);
        }
    };

    // Top & Battery banner
    private Chip chipHotspotIp;
    private MaterialCardView cardBatteryBanner;
    private MaterialButton btnDismissBattery;
    private MaterialButton btnAllowBattery;

    // Media card
    private MaterialButton btnPickVideo;
    private TextView tvFileName;
    private TextView tvFileSize;
    private Chip chipMime;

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

    // Remote control views
    private Chip chipActiveTarget;
    private TextView tvNowPlayingTitle;
    private TextView tvServerStats;
    private SeekBar seekBarPosition;
    private TextView tvElapsed;
    private TextView tvDuration;
    private MaterialButton btnSeekBack;
    private MaterialButton btnPlayPause;
    private MaterialButton btnSeekFwd;
    private MaterialButton btnStop;
    private SeekBar seekBarVolume;
    private TextView tvVolumePercent;
    private View layoutExtraControls;
    private MaterialButton btnSpeed;
    private MaterialButton btnAudioTrack;
    private MaterialButton btnAspectRatio;
    private TextView tvDlnaRemoteHint;

    private final ActivityResultLauncher<String[]> openVideoLauncher =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> {
                if (uri != null) {
                    loadVideoUri(uri);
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

            if (pendingMediaItem != null) {
                castService.setMediaItem(pendingMediaItem);
            } else if (castService.getCurrentMediaItem() != null) {
                pendingMediaItem = castService.getCurrentMediaItem();
                renderMediaItem(pendingMediaItem);
            }

            if (castService.getSelectedDlnaDevice() != null) {
                selectedDevice = castService.getSelectedDlnaDevice();
                addOrUpdateDevice(selectedDevice);
            }

            castService.setSelectedMode(selectedMode);
            if (selectedMode == CastMode.DLNA_PUSH || selectedMode == CastMode.WEB_RECEIVER) {
                castService.ensureHttpServerStarted();
            }
            refreshNetworkAndServerStatus();
            refreshMiracastUi();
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
        selectedMode = prefs.getLastWorkingMode();

        bindViews();
        wireListeners();
        selectMode(selectedMode);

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
        updateBatteryBannerVisibility();
        refreshNetworkAndServerStatus();
        refreshMiracastUi();
        uiHandler.removeCallbacks(statsTicker);
        uiHandler.post(statsTicker);
    }

    @Override
    protected void onPause() {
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
        super.onDestroy();
    }

    private void bindViews() {
        chipHotspotIp = findViewById(R.id.chipHotspotIp);
        cardBatteryBanner = findViewById(R.id.cardBatteryBanner);
        btnDismissBattery = findViewById(R.id.btnDismissBattery);
        btnAllowBattery = findViewById(R.id.btnAllowBattery);

        btnPickVideo = findViewById(R.id.btnPickVideo);
        tvFileName = findViewById(R.id.tvFileName);
        tvFileSize = findViewById(R.id.tvFileSize);
        chipMime = findViewById(R.id.chipMime);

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

        chipActiveTarget = findViewById(R.id.chipActiveTarget);
        tvNowPlayingTitle = findViewById(R.id.tvNowPlayingTitle);
        tvServerStats = findViewById(R.id.tvServerStats);
        seekBarPosition = findViewById(R.id.seekBarPosition);
        tvElapsed = findViewById(R.id.tvElapsed);
        tvDuration = findViewById(R.id.tvDuration);
        btnSeekBack = findViewById(R.id.btnSeekBack);
        btnPlayPause = findViewById(R.id.btnPlayPause);
        btnSeekFwd = findViewById(R.id.btnSeekFwd);
        btnStop = findViewById(R.id.btnStop);
        seekBarVolume = findViewById(R.id.seekBarVolume);
        tvVolumePercent = findViewById(R.id.tvVolumePercent);
        layoutExtraControls = findViewById(R.id.layoutExtraControls);
        btnSpeed = findViewById(R.id.btnSpeed);
        btnAudioTrack = findViewById(R.id.btnAudioTrack);
        btnAspectRatio = findViewById(R.id.btnAspectRatio);
        tvDlnaRemoteHint = findViewById(R.id.tvDlnaRemoteHint);
    }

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

        btnPickVideo.setOnClickListener(v -> openVideoLauncher.launch(new String[]{"video/*"}));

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

        btnSeekBack.setOnClickListener(v -> {
            if (castService != null) castService.seekBy(-SEEK_STEP_MS);
        });
        btnPlayPause.setOnClickListener(v -> {
            if (castService != null) castService.togglePlayPause();
        });
        btnSeekFwd.setOnClickListener(v -> {
            if (castService != null) castService.seekBy(SEEK_STEP_MS);
        });
        btnStop.setOnClickListener(v -> {
            if (castService != null) castService.stopCast();
        });

        btnSpeed.setOnClickListener(v -> showSpeedDialog());
        btnAudioTrack.setOnClickListener(v -> showAudioTrackDialog());
        btnAspectRatio.setOnClickListener(v -> {
            if (castService != null && latestPlaybackState.isActive()) {
                castService.setFillScreen(!latestPlaybackState.isFillScreen());
            }
        });

        seekBarPosition.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (fromUser && latestDurationMs > 0L) {
                    long previewMs = Math.round((progress / 1000.0) * latestDurationMs);
                    tvElapsed.setText(MediaUriHelper.formatDuration(previewMs));
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
                isUserSeeking = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                isUserSeeking = false;
                if (castService != null && latestDurationMs > 0L) {
                    long targetMs = Math.round((seekBar.getProgress() / 1000.0) * latestDurationMs);
                    castService.seekTo(targetMs);
                }
            }
        });

        seekBarVolume.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (fromUser) {
                    tvVolumePercent.setText(progress + "%");
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
                isUserAdjustingVolume = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                isUserAdjustingVolume = false;
                if (castService != null) {
                    castService.setVolume(seekBar.getProgress());
                }
            }
        });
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
        Uri uri = null;
        if (Intent.ACTION_SEND.equals(action)) {
            uri = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri.class);
        } else if (Intent.ACTION_VIEW.equals(action)) {
            uri = intent.getData();
        }
        if (uri != null) {
            loadVideoUri(uri);
        }
    }

    private void loadVideoUri(Uri uri) {
        MediaItem item = MediaUriHelper.resolveMediaItem(this, uri);
        if (item == null) {
            Toast.makeText(this, "Unable to open selected video", Toast.LENGTH_SHORT).show();
            return;
        }
        pendingMediaItem = item;
        renderMediaItem(item);
        if (castService != null) {
            castService.setMediaItem(item);
        }
    }

    private void renderMediaItem(MediaItem item) {
        if (item == null) return;
        tvFileName.setText(item.getDisplayName());
        tvFileSize.setText(MediaUriHelper.formatFileSize(item.getFileSizeBytes()));
        chipMime.setText(item.getMimeType());
        chipMime.setVisibility(View.VISIBLE);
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
        updateExtraControls(latestPlaybackState);
        refreshNetworkAndServerStatus();
        refreshMiracastUi();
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

    private void startDlnaScan() {
        if (castService == null) return;
        progressScan.setVisibility(View.VISIBLE);
        tvDlnaHint.setText(R.string.dlna_scanning);
        String manualOrSaved = etManualIp.getText() != null
                ? etManualIp.getText().toString().trim()
                : prefs.getLastTvIp();

        castService.getDlnaDiscovery().startScan(manualOrSaved, new DlnaDiscovery.DiscoveryListener() {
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
        if (selectedDevice == null) {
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

    private void startCasting() {
        if (castService == null) return;
        if (pendingMediaItem == null) {
            Toast.makeText(this, R.string.pick_video_first, Toast.LENGTH_SHORT).show();
            return;
        }
        if (selectedMode == CastMode.DLNA_PUSH && selectedDevice == null) {
            String manualIp = etManualIp.getText() != null ? etManualIp.getText().toString().trim() : "";
            if (!manualIp.isEmpty()) {
                prefs.setLastTvIp(manualIp);
                progressScan.setVisibility(View.VISIBLE);
                castService.getDlnaDiscovery().probeSingleTarget(manualIp, new DlnaDiscovery.DiscoveryListener() {
                    @Override
                    public void onDeviceFound(DlnaDevice device) {
                        runOnUiThread(() -> {
                            addOrUpdateDevice(device);
                            selectDlnaDevice(device);
                            startCasting();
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

        castService.setMediaItem(pendingMediaItem);
        castService.setSelectedMode(selectedMode);
        if (selectedMode == CastMode.DLNA_PUSH) {
            castService.setSelectedDlnaDevice(selectedDevice);
        }

        String err = castService.startCast();
        if (err != null) {
            Toast.makeText(this, err, Toast.LENGTH_SHORT).show();
            return;
        }

        Intent fgIntent = new Intent(this, CastService.class);
        fgIntent.setAction(CastService.ACTION_START_CAST);
        ContextCompat.startForegroundService(this, fgIntent);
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
        String ip = NetworkUtils.getBestLocalIpv4();
        int port = castService != null ? castService.getHttpPort() : prefs.getPreferredPort();

        if (ip == null || ip.isEmpty()) {
            chipHotspotIp.setText(R.string.ip_not_found);
            tvWebUrl.setText("http://<Hotspot-IP>:" + port + "/tv");
        } else {
            chipHotspotIp.setText(ip + ":" + port);
            tvWebUrl.setText("http://" + ip + ":" + port + "/tv");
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

            if (selectedMode == CastMode.DLNA_PUSH || selectedMode == CastMode.WEB_RECEIVER) {
                int clients = castService.getActiveHttpConnections();
                double mbServed = castService.getBytesServed() / (1024.0 * 1024.0);
                tvServerStats.setVisibility(View.VISIBLE);
                tvServerStats.setText(String.format(
                        Locale.US, "Clients: %d · %.1f MB streamed", clients, mbServed));
            } else {
                tvServerStats.setVisibility(View.GONE);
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

    @Override
    public void onPlaybackStateUpdated(PlaybackState state) {
        latestPlaybackState = state != null ? state : PlaybackState.idle(selectedMode);
        latestDurationMs = latestPlaybackState.getDurationMs();

        if (latestPlaybackState.isActive()) {
            String title = pendingMediaItem != null
                    ? pendingMediaItem.getDisplayName()
                    : getString(R.string.app_name);
            tvNowPlayingTitle.setText(title + " · " + latestPlaybackState.getStatusText());
            chipActiveTarget.setText(latestPlaybackState.getTargetName().isEmpty()
                    ? latestPlaybackState.getMode().name()
                    : latestPlaybackState.getTargetName());
            chipActiveTarget.setVisibility(View.VISIBLE);
        } else {
            tvNowPlayingTitle.setText(latestPlaybackState.getStatusText().isEmpty()
                    || "Idle".equals(latestPlaybackState.getStatusText())
                    ? getString(R.string.idle_status)
                    : latestPlaybackState.getStatusText());
            chipActiveTarget.setVisibility(View.GONE);
        }

        btnPlayPause.setIconResource(latestPlaybackState.isPlaying() ? R.drawable.ic_pause : R.drawable.ic_play);

        if (!isUserSeeking) {
            tvElapsed.setText(MediaUriHelper.formatDuration(latestPlaybackState.getPositionMs()));
            tvDuration.setText(MediaUriHelper.formatDuration(latestPlaybackState.getDurationMs()));
            if (latestPlaybackState.getDurationMs() > 0L) {
                int progress = (int) Math.min(1000L,
                        Math.round((latestPlaybackState.getPositionMs() * 1000.0) / latestPlaybackState.getDurationMs()));
                seekBarPosition.setProgress(progress);
            } else {
                seekBarPosition.setProgress(0);
            }
        }

        if (!isUserAdjustingVolume) {
            int vol = latestPlaybackState.getVolumePercent();
            if (vol < 0) {
                seekBarVolume.setEnabled(false);
                tvVolumePercent.setText(R.string.volume_unsupported);
            } else {
                seekBarVolume.setEnabled(true);
                seekBarVolume.setProgress(vol);
                tvVolumePercent.setText(vol + "%");
            }
        }

        updateExtraControls(latestPlaybackState);
    }

    private void updateExtraControls(PlaybackState state) {
        if (layoutExtraControls == null) {
            return;
        }
        CastMode effectiveMode = state.isActive() ? state.getMode() : selectedMode;
        boolean showSpeed = (effectiveMode == CastMode.WEB_RECEIVER || effectiveMode == CastMode.MIRACAST_SPLIT);
        List<AudioTrackOption> tracks = state.getAudioTracks();
        boolean showAudio = (effectiveMode == CastMode.MIRACAST_SPLIT && tracks != null && !tracks.isEmpty());
        boolean showAspect = (effectiveMode == CastMode.MIRACAST_SPLIT);

        btnSpeed.setVisibility(showSpeed ? View.VISIBLE : View.GONE);
        btnSpeed.setEnabled(state.isActive());
        btnSpeed.setText(formatSpeed(state.getPlaybackSpeed()));

        btnAudioTrack.setVisibility(showAudio ? View.VISIBLE : View.GONE);
        btnAudioTrack.setEnabled(state.isActive());
        if (showAudio) {
            String trackLabel = tracks.get(0).getLabel();
            int selIdx = state.getSelectedAudioTrackIndex();
            for (AudioTrackOption opt : tracks) {
                if (opt.getTrackIndex() == selIdx) {
                    trackLabel = opt.getLabel();
                    break;
                }
            }
            btnAudioTrack.setText("Audio: " + trackLabel);
        }

        btnAspectRatio.setVisibility(showAspect ? View.VISIBLE : View.GONE);
        btnAspectRatio.setEnabled(state.isActive());
        btnAspectRatio.setText(state.isFillScreen() ? R.string.aspect_fill : R.string.aspect_fit);

        layoutExtraControls.setVisibility((showSpeed || showAudio || showAspect) ? View.VISIBLE : View.GONE);

        boolean showDlnaHint = state.isActive() && state.getMode() == CastMode.DLNA_PUSH;
        tvDlnaRemoteHint.setVisibility(showDlnaHint ? View.VISIBLE : View.GONE);
    }

    private void showSpeedDialog() {
        if (castService == null || !latestPlaybackState.isActive()) {
            return;
        }
        float current = latestPlaybackState.getPlaybackSpeed();
        int checked = 1;
        for (int i = 0; i < SPEED_OPTIONS.length; i++) {
            if (Math.abs(SPEED_OPTIONS[i] - current) < 0.05f) {
                checked = i;
                break;
            }
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.speed_dialog_title)
                .setSingleChoiceItems(SPEED_LABELS, checked, (dialog, which) -> {
                    if (which >= 0 && which < SPEED_OPTIONS.length && castService != null) {
                        castService.setPlaybackSpeed(SPEED_OPTIONS[which]);
                    }
                    dialog.dismiss();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void showAudioTrackDialog() {
        if (castService == null || !latestPlaybackState.isActive()) {
            return;
        }
        List<AudioTrackOption> tracks = latestPlaybackState.getAudioTracks();
        if (tracks.isEmpty()) {
            return;
        }
        String[] labels = new String[tracks.size()];
        int checked = 0;
        int selIdx = latestPlaybackState.getSelectedAudioTrackIndex();
        for (int i = 0; i < tracks.size(); i++) {
            AudioTrackOption opt = tracks.get(i);
            labels[i] = opt.getLabel();
            if (opt.getTrackIndex() == selIdx) {
                checked = i;
            }
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.audio_track_dialog_title)
                .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                    if (which >= 0 && which < tracks.size() && castService != null) {
                        castService.selectAudioTrack(tracks.get(which).getTrackIndex());
                    }
                    dialog.dismiss();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private static String formatSpeed(float speed) {
        if (Math.abs(speed - 0.75f) < 0.05f) return "0.75x";
        if (Math.abs(speed - 1.25f) < 0.05f) return "1.25x";
        if (Math.abs(speed - 1.5f) < 0.05f) return "1.5x";
        if (Math.abs(speed - 2.0f) < 0.05f) return "2.0x";
        return String.format(Locale.US, "%.1fx", speed);
    }

    @Override
    public void onSecondaryDisplaysUpdated(List<Display> displays) {
        renderMiracastDisplays(displays);
    }
}
