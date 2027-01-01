package com.oilij.lantvcast.ui;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Display;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.chip.Chip;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.oilij.lantvcast.R;
import com.oilij.lantvcast.model.AudioTrackOption;
import com.oilij.lantvcast.model.CastMode;
import com.oilij.lantvcast.model.MediaItem;
import com.oilij.lantvcast.model.MediaType;
import com.oilij.lantvcast.model.PlaybackState;
import com.oilij.lantvcast.model.QueueMediaFilter;
import com.oilij.lantvcast.model.RepeatMode;
import com.oilij.lantvcast.service.CastService;
import com.oilij.lantvcast.util.MediaArtworkLoader;
import com.oilij.lantvcast.util.MediaUriHelper;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class NowPlayingActivity extends AppCompatActivity implements CastService.ServiceStateObserver {

    private static final long SEEK_STEP_MS = 15000L;
    private static final float[] SPEED_OPTIONS = {0.75f, 1.0f, 1.25f, 1.5f, 2.0f};
    private static final String[] SPEED_LABELS = {"0.75x", "1.0x", "1.25x", "1.5x", "2.0x"};

    private CastService castService;
    private boolean serviceBound = false;
    private PlaybackState latestPlaybackState = PlaybackState.idle(CastMode.DLNA_PUSH);
    private MediaItem currentItem;
    private String currentArtworkKey = "";

    private boolean isUserSeeking = false;
    private boolean isUserAdjustingVolume = false;
    private long lastHardwareVolumeKeyMs = 0L;
    private long latestDurationMs = 0L;
    private int lastNonZeroVolume = 50;
    private boolean sawActiveSession = false;
    private boolean userTriggeredStop = false;

    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private final Runnable statsTicker = new Runnable() {
        @Override
        public void run() {
            refreshTelemetry();
            uiHandler.postDelayed(this, 1000L);
        }
    };

    // Views
    private View layoutNowPlayingRoot;
    private View layoutPlayerTopBar;
    private View layoutPlayerBottomBar;
    private MaterialButton btnPlayerBack;
    private TextView tvTargetModePill;
    private TextView tvFilterQueueBadge;
    private MaterialButton btnOpenQueue;

    private ImageView ivArtworkPlaceholder;
    private ImageView ivArtwork;
    private TextView tvPlayerTitle;
    private Chip chipMediaExtMime;
    private Chip chipFileSize;
    private Chip chipPhotoRotationBadge;
    private TextView tvLiveTelemetry;
    private TextView tvPlayerStatusLine;

    private SeekBar seekBarPosition;
    private View layoutTimestamps;
    private TextView tvElapsed;
    private TextView tvDuration;

    private MaterialButton btnPrevTrack;
    private MaterialButton btnSeekBack;
    private MaterialButton btnPlayPause;
    private MaterialButton btnSeekFwd;
    private MaterialButton btnNextTrack;

    private Chip chipSlideshowInterval;
    private Chip chipRotate;
    private Chip chipRepeat;
    private Chip chipShuffle;
    private Chip chipSpeed;
    private Chip chipAudioTrack;
    private Chip chipAspectRatio;
    private TextView tvModeHint;

    private MaterialButton btnMute;
    private SeekBar seekBarVolume;
    private TextView tvVolumePercent;
    private MaterialButton btnStopCast;

    // Queue Bottom Sheet
    private BottomSheetDialog queueSheetDialog;
    private TextView tvQueueSheetHeader;
    private TextView tvQueueSheetEmpty;
    private ListView lvQueueSheet;
    private QueueSheetAdapter queueSheetAdapter;
    private final List<MediaItem> sheetQueueItems = new ArrayList<>();
    private int sheetCurrentIndex = -1;

    private final ServiceConnection serviceConnection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            CastService.LocalBinder binder = (CastService.LocalBinder) service;
            castService = binder.getService();
            serviceBound = true;
            castService.addObserver(NowPlayingActivity.this);
            renderAll();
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
        setContentView(R.layout.activity_now_playing);
        configureSystemBarIcons();

        bindViews();
        applyWindowInsets();
        wireListeners();
        setupBackNavigation();
        bindCastService();
    }

    @Override
    protected void onResume() {
        super.onResume();
        uiHandler.removeCallbacks(statsTicker);
        uiHandler.post(statsTicker);
        if (castService != null) {
            renderAll();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        uiHandler.removeCallbacks(statsTicker);
    }

    @Override
    protected void onDestroy() {
        if (queueSheetDialog != null && queueSheetDialog.isShowing()) {
            queueSheetDialog.dismiss();
        }
        if (serviceBound && castService != null) {
            castService.removeObserver(this);
            unbindService(serviceConnection);
            serviceBound = false;
        }
        super.onDestroy();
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
                int currentVol = seekBarVolume != null && seekBarVolume.isEnabled()
                        ? seekBarVolume.getProgress()
                        : latestPlaybackState.getVolumePercent();
                int delta = (keyCode == KeyEvent.KEYCODE_VOLUME_UP) ? 5 : -5;
                int nextVol = Math.max(0, Math.min(100, currentVol + delta));
                if (nextVol > 0) {
                    lastNonZeroVolume = nextVol;
                }
                lastHardwareVolumeKeyMs = SystemClock.elapsedRealtime();
                seekBarVolume.setProgress(nextVol);
                tvVolumePercent.setText(nextVol + "%");
                btnMute.setIconResource(nextVol == 0 ? R.drawable.ic_volume_off : R.drawable.ic_volume);
                latestPlaybackState = latestPlaybackState.withVolumePercent(nextVol);
                castService.setVolume(nextVol);
                return true;
            }
        }
        return super.onKeyDown(keyCode, event);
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

    private void bindViews() {
        layoutNowPlayingRoot = findViewById(R.id.layoutNowPlayingRoot);
        layoutPlayerTopBar = findViewById(R.id.layoutPlayerTopBar);
        layoutPlayerBottomBar = findViewById(R.id.layoutPlayerBottomBar);
        btnPlayerBack = findViewById(R.id.btnPlayerBack);
        tvTargetModePill = findViewById(R.id.tvTargetModePill);
        tvFilterQueueBadge = findViewById(R.id.tvFilterQueueBadge);
        btnOpenQueue = findViewById(R.id.btnOpenQueue);

        ivArtworkPlaceholder = findViewById(R.id.ivArtworkPlaceholder);
        ivArtwork = findViewById(R.id.ivArtwork);
        tvPlayerTitle = findViewById(R.id.tvPlayerTitle);
        chipMediaExtMime = findViewById(R.id.chipMediaExtMime);
        chipFileSize = findViewById(R.id.chipFileSize);
        chipPhotoRotationBadge = findViewById(R.id.chipPhotoRotationBadge);
        tvLiveTelemetry = findViewById(R.id.tvLiveTelemetry);
        tvPlayerStatusLine = findViewById(R.id.tvPlayerStatusLine);

        seekBarPosition = findViewById(R.id.seekBarPosition);
        layoutTimestamps = findViewById(R.id.layoutTimestamps);
        tvElapsed = findViewById(R.id.tvElapsed);
        tvDuration = findViewById(R.id.tvDuration);

        btnPrevTrack = findViewById(R.id.btnPrevTrack);
        btnSeekBack = findViewById(R.id.btnSeekBack);
        btnPlayPause = findViewById(R.id.btnPlayPause);
        btnSeekFwd = findViewById(R.id.btnSeekFwd);
        btnNextTrack = findViewById(R.id.btnNextTrack);

        chipSlideshowInterval = findViewById(R.id.chipSlideshowInterval);
        chipRotate = findViewById(R.id.chipRotate);
        chipRepeat = findViewById(R.id.chipRepeat);
        chipShuffle = findViewById(R.id.chipShuffle);
        chipSpeed = findViewById(R.id.chipSpeed);
        chipAudioTrack = findViewById(R.id.chipAudioTrack);
        chipAspectRatio = findViewById(R.id.chipAspectRatio);
        tvModeHint = findViewById(R.id.tvModeHint);

        btnMute = findViewById(R.id.btnMute);
        seekBarVolume = findViewById(R.id.seekBarVolume);
        tvVolumePercent = findViewById(R.id.tvVolumePercent);
        btnStopCast = findViewById(R.id.btnStopCast);
    }

    private void applyWindowInsets() {
        if (layoutNowPlayingRoot == null || layoutPlayerTopBar == null || layoutPlayerBottomBar == null) {
            return;
        }
        final int topBaseLeft = layoutPlayerTopBar.getPaddingLeft();
        final int topBaseTop = layoutPlayerTopBar.getPaddingTop();
        final int topBaseRight = layoutPlayerTopBar.getPaddingRight();
        final int topBaseBottom = layoutPlayerTopBar.getPaddingBottom();

        final int bottomBaseLeft = layoutPlayerBottomBar.getPaddingLeft();
        final int bottomBaseTop = layoutPlayerBottomBar.getPaddingTop();
        final int bottomBaseRight = layoutPlayerBottomBar.getPaddingRight();
        final int bottomBaseBottom = layoutPlayerBottomBar.getPaddingBottom();

        View scroll = findViewById(R.id.scrollNowPlaying);
        final int scrollBaseLeft = scroll != null ? scroll.getPaddingLeft() : 0;
        final int scrollBaseTop = scroll != null ? scroll.getPaddingTop() : 0;
        final int scrollBaseRight = scroll != null ? scroll.getPaddingRight() : 0;
        final int scrollBaseBottom = scroll != null ? scroll.getPaddingBottom() : 0;

        ViewCompat.setOnApplyWindowInsetsListener(layoutNowPlayingRoot, (v, windowInsets) -> {
            Insets insets = windowInsets.getInsets(
                    WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            layoutPlayerTopBar.setPadding(
                    topBaseLeft + insets.left,
                    topBaseTop + insets.top,
                    topBaseRight + insets.right,
                    topBaseBottom);
            if (scroll != null) {
                scroll.setPadding(
                        scrollBaseLeft + insets.left,
                        scrollBaseTop,
                        scrollBaseRight + insets.right,
                        scrollBaseBottom);
            }
            layoutPlayerBottomBar.setPadding(
                    bottomBaseLeft + insets.left,
                    bottomBaseTop,
                    bottomBaseRight + insets.right,
                    bottomBaseBottom + insets.bottom);
            return WindowInsetsCompat.CONSUMED;
        });
        ViewCompat.requestApplyInsets(layoutNowPlayingRoot);
    }

    private void wireListeners() {
        btnPlayerBack.setOnClickListener(v -> getOnBackPressedDispatcher().onBackPressed());
        btnOpenQueue.setOnClickListener(v -> showQueueBottomSheet());

        btnPrevTrack.setOnClickListener(v -> {
            if (castService != null) {
                String err = castService.playPrevious();
                if (err != null) {
                    Toast.makeText(this, err, Toast.LENGTH_SHORT).show();
                }
            }
        });
        btnSeekBack.setOnClickListener(v -> {
            if (castService != null) {
                castService.seekBy(-SEEK_STEP_MS);
            }
        });
        btnPlayPause.setOnClickListener(v -> {
            if (castService != null) {
                castService.togglePlayPause();
            }
        });
        btnSeekFwd.setOnClickListener(v -> {
            if (castService != null) {
                castService.seekBy(SEEK_STEP_MS);
            }
        });
        btnNextTrack.setOnClickListener(v -> {
            if (castService != null) {
                String err = castService.playNext(true);
                if (err != null) {
                    Toast.makeText(this, err, Toast.LENGTH_SHORT).show();
                }
            }
        });

        chipSlideshowInterval.setOnClickListener(v -> {
            if (castService != null) {
                castService.cycleSlideshowInterval();
            }
        });
        chipRotate.setOnClickListener(v -> {
            if (castService != null) {
                castService.rotatePhoto90();
            }
        });
        chipRepeat.setOnClickListener(v -> {
            if (castService != null) {
                castService.cycleRepeatMode();
            }
        });
        chipShuffle.setOnClickListener(v -> {
            if (castService != null) {
                castService.toggleShuffle();
            }
        });
        chipSpeed.setOnClickListener(v -> showSpeedDialog());
        chipAudioTrack.setOnClickListener(v -> showAudioTrackDialog());
        chipAspectRatio.setOnClickListener(v -> {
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

        btnMute.setOnClickListener(v -> toggleMute());

        seekBarVolume.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (fromUser) {
                    tvVolumePercent.setText(progress + "%");
                    btnMute.setIconResource(progress == 0 ? R.drawable.ic_volume_off : R.drawable.ic_volume);
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
                isUserAdjustingVolume = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                isUserAdjustingVolume = false;
                int vol = seekBar.getProgress();
                if (vol > 0) {
                    lastNonZeroVolume = vol;
                }
                if (castService != null) {
                    castService.setVolume(vol);
                }
            }
        });

        btnStopCast.setOnClickListener(v -> {
            userTriggeredStop = true;
            if (castService != null) {
                castService.stopCast();
            }
            getOnBackPressedDispatcher().onBackPressed();
        });
    }

    private void setupBackNavigation() {
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (isTaskRoot()) {
                    Intent mainIntent = new Intent(NowPlayingActivity.this, MainActivity.class);
                    mainIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                    startActivity(mainIntent);
                }
                finish();
            }
        });
    }

    private void bindCastService() {
        Intent serviceIntent = new Intent(this, CastService.class);
        bindService(serviceIntent, serviceConnection, Context.BIND_AUTO_CREATE);
    }

    private void toggleMute() {
        if (castService == null || !latestPlaybackState.isActive()) {
            return;
        }
        int current = latestPlaybackState.getVolumePercent();
        if (current < 0) {
            return;
        }
        int next;
        if (current > 0) {
            lastNonZeroVolume = current;
            next = 0;
        } else {
            next = lastNonZeroVolume > 0 ? lastNonZeroVolume : 50;
        }
        seekBarVolume.setProgress(next);
        tvVolumePercent.setText(next + "%");
        btnMute.setIconResource(next == 0 ? R.drawable.ic_volume_off : R.drawable.ic_volume);
        latestPlaybackState = latestPlaybackState.withVolumePercent(next);
        castService.setVolume(next);
    }

    private void renderAll() {
        if (castService == null) {
            return;
        }
        currentItem = castService.getCurrentMediaItem();
        latestPlaybackState = castService.getCurrentPlaybackState();
        latestDurationMs = latestPlaybackState.getDurationMs();
        renderItemMetadata(currentItem, latestPlaybackState);
        renderPlaybackState(latestPlaybackState);
        refreshTelemetry();
    }

    private void renderItemMetadata(MediaItem item, PlaybackState state) {
        if (item == null) {
            tvPlayerTitle.setText(R.string.no_video_selected);
            chipMediaExtMime.setVisibility(View.GONE);
            chipFileSize.setVisibility(View.GONE);
            chipPhotoRotationBadge.setVisibility(View.GONE);
            currentArtworkKey = "";
            ivArtwork.setVisibility(View.GONE);
            ivArtworkPlaceholder.setVisibility(View.VISIBLE);
            ivArtworkPlaceholder.setImageResource(R.drawable.ic_movie);
            return;
        }

        tvPlayerTitle.setText(item.getDisplayName());
        String ext = item.getFileExtension().toUpperCase(Locale.US);
        chipMediaExtMime.setText(ext + " · " + item.getMimeType());
        chipMediaExtMime.setVisibility(View.VISIBLE);

        chipFileSize.setText(MediaUriHelper.formatFileSize(item.getFileSizeBytes()));
        chipFileSize.setVisibility(View.VISIBLE);

        MediaType type = item.getMediaType();
        int placeholderRes = R.drawable.ic_movie;
        if (type == MediaType.AUDIO) {
            placeholderRes = R.drawable.ic_music;
        } else if (type == MediaType.IMAGE) {
            placeholderRes = R.drawable.ic_photo;
        }
        ivArtworkPlaceholder.setImageResource(placeholderRes);

        int rot = (type == MediaType.IMAGE && state.getMode() != CastMode.DLNA_PUSH)
                ? state.getPhotoRotationDegrees()
                : 0;
        if (rot > 0) {
            chipPhotoRotationBadge.setText(rot + "°");
            chipPhotoRotationBadge.setVisibility(View.VISIBLE);
        } else {
            chipPhotoRotationBadge.setVisibility(View.GONE);
        }
        ivArtwork.setRotation(rot);

        final String key = MediaArtworkLoader.buildRequestKey(item);
        if (!key.equals(currentArtworkKey)) {
            currentArtworkKey = key;
            Bitmap cached = MediaArtworkLoader.getCached(key);
            if (cached != null && !cached.isRecycled()) {
                applyLoadedArtwork(cached, type);
            } else {
                ivArtwork.setImageDrawable(null);
                ivArtwork.setVisibility(View.GONE);
                ivArtworkPlaceholder.setVisibility(View.VISIBLE);
                MediaArtworkLoader.loadArtworkAsync(this, item, (loadedKey, bitmap) -> {
                    if (!key.equals(currentArtworkKey) || isFinishing() || isDestroyed()) {
                        return;
                    }
                    if (bitmap != null && !bitmap.isRecycled()) {
                        applyLoadedArtwork(bitmap, type);
                    } else {
                        ivArtwork.setVisibility(View.GONE);
                        ivArtworkPlaceholder.setVisibility(View.VISIBLE);
                    }
                });
            }
        }
    }

    private void applyLoadedArtwork(Bitmap bitmap, MediaType type) {
        ivArtwork.setScaleType(type == MediaType.IMAGE
                ? ImageView.ScaleType.FIT_CENTER
                : ImageView.ScaleType.CENTER_CROP);
        ivArtwork.setImageBitmap(bitmap);
        ivArtwork.setVisibility(View.VISIBLE);
        ivArtworkPlaceholder.setVisibility(View.GONE);
    }

    private void renderPlaybackState(PlaybackState state) {
        if (state == null) {
            return;
        }
        latestPlaybackState = state;
        latestDurationMs = state.getDurationMs();

        if (state.isActive()) {
            sawActiveSession = true;
        } else if (sawActiveSession && !userTriggeredStop) {
            String status = state.getStatusText();
            if (status != null && !status.isEmpty() && !"Idle".equals(status)) {
                Toast.makeText(this, status, Toast.LENGTH_LONG).show();
            }
            getOnBackPressedDispatcher().onBackPressed();
            return;
        }

        CastMode mode = state.getMode();
        String modeLabel = getModeDisplayName(mode);
        String target = !state.getTargetName().isEmpty() ? state.getTargetName() : modeLabel;
        tvTargetModePill.setText(target.equals(modeLabel) ? modeLabel : (target + " · " + modeLabel));

        QueueMediaFilter filter = state.getQueueMediaFilter();
        int qSize = state.getQueueSize();
        int qPos = (qSize > 0 && state.getQueueIndex() >= 0) ? (state.getQueueIndex() + 1) : 0;
        tvFilterQueueBadge.setText(String.format(
                Locale.US, "%s · %d / %d", filter.getLabel(), qPos, qSize));

        MediaType mediaType = currentItem != null ? currentItem.getMediaType() : MediaType.VIDEO;
        boolean isImage = (mediaType == MediaType.IMAGE);
        boolean isAudio = (mediaType == MediaType.AUDIO);

        if (isImage) {
            String slideText = state.isPlaying()
                    ? String.format(Locale.US, "Slideshow (%ds)", state.getSlideshowIntervalSec())
                    : String.format(Locale.US, "Slideshow paused (%ds)", state.getSlideshowIntervalSec());
            String baseStatus = state.getStatusText().isEmpty() ? "" : (state.getStatusText() + " · ");
            tvPlayerStatusLine.setText(baseStatus + slideText);
        } else {
            tvPlayerStatusLine.setText(state.getStatusText());
        }

        // Photo rotation sync on preview
        int rot = (isImage && mode != CastMode.DLNA_PUSH) ? state.getPhotoRotationDegrees() : 0;
        if (rot > 0) {
            chipPhotoRotationBadge.setText(rot + "°");
            chipPhotoRotationBadge.setVisibility(View.VISIBLE);
        } else {
            chipPhotoRotationBadge.setVisibility(View.GONE);
        }
        ivArtwork.setRotation(rot);

        // Adaptive SeekBar & Transport visibility
        seekBarPosition.setVisibility(isImage ? View.GONE : View.VISIBLE);
        layoutTimestamps.setVisibility(isImage ? View.GONE : View.VISIBLE);
        btnSeekBack.setVisibility(isImage ? View.GONE : View.VISIBLE);
        btnSeekFwd.setVisibility(isImage ? View.GONE : View.VISIBLE);

        btnPlayPause.setIconResource(state.isPlaying() ? R.drawable.ic_pause : R.drawable.ic_play);

        if (!isImage && !isUserSeeking) {
            tvElapsed.setText(MediaUriHelper.formatDuration(state.getPositionMs()));
            tvDuration.setText(MediaUriHelper.formatDuration(state.getDurationMs()));
            if (state.getDurationMs() > 0L) {
                int progress = (int) Math.min(1000L,
                        Math.round((state.getPositionMs() * 1000.0) / state.getDurationMs()));
                seekBarPosition.setProgress(progress);
            } else {
                seekBarPosition.setProgress(0);
            }
        }

        boolean canPrev = qSize > 0;
        boolean canNext = qSize > 1
                && (state.getQueueIndex() + 1 < qSize
                || state.getRepeatMode() == RepeatMode.ALL
                || state.isShuffleEnabled());
        btnPrevTrack.setEnabled(canPrev);
        btnNextTrack.setEnabled(canNext);

        // Secondary chips
        RepeatMode rMode = state.getRepeatMode();
        chipRepeat.setText(getString(R.string.repeat_fmt, rMode.getLabel()));
        chipRepeat.setChipIconResource(rMode == RepeatMode.ONE ? R.drawable.ic_repeat_one : R.drawable.ic_repeat);

        chipShuffle.setChecked(state.isShuffleEnabled());

        if (isImage) {
            chipSlideshowInterval.setVisibility(View.VISIBLE);
            chipSlideshowInterval.setText(getString(
                    R.string.slideshow_interval_fmt, state.getSlideshowIntervalSec()));

            chipRotate.setVisibility(View.VISIBLE);
            boolean rotateAllowed = (mode != CastMode.DLNA_PUSH) && state.isActive();
            chipRotate.setEnabled(rotateAllowed);

            chipSpeed.setVisibility(View.GONE);
            chipAudioTrack.setVisibility(View.GONE);
            chipAspectRatio.setVisibility(View.GONE);

            if (mode == CastMode.DLNA_PUSH) {
                tvModeHint.setText(R.string.rotate_dlna_hint);
                tvModeHint.setVisibility(View.VISIBLE);
            } else {
                tvModeHint.setVisibility(View.GONE);
            }
        } else {
            chipSlideshowInterval.setVisibility(View.GONE);
            chipRotate.setVisibility(View.GONE);

            boolean showSpeed = (mode == CastMode.WEB_RECEIVER || mode == CastMode.MIRACAST_SPLIT);
            List<AudioTrackOption> tracks = state.getAudioTracks();
            boolean showAudio = !isAudio && mode == CastMode.MIRACAST_SPLIT
                    && tracks != null && !tracks.isEmpty();
            boolean showAspect = !isAudio && mode == CastMode.MIRACAST_SPLIT;

            chipSpeed.setVisibility(showSpeed ? View.VISIBLE : View.GONE);
            chipSpeed.setEnabled(state.isActive());
            chipSpeed.setText(formatSpeed(state.getPlaybackSpeed()));

            chipAudioTrack.setVisibility(showAudio ? View.VISIBLE : View.GONE);
            chipAudioTrack.setEnabled(state.isActive());
            if (showAudio) {
                String trackLabel = tracks.get(0).getLabel();
                int selIdx = state.getSelectedAudioTrackIndex();
                for (AudioTrackOption opt : tracks) {
                    if (opt.getTrackIndex() == selIdx) {
                        trackLabel = opt.getLabel();
                        break;
                    }
                }
                chipAudioTrack.setText("Audio: " + trackLabel);
            }

            chipAspectRatio.setVisibility(showAspect ? View.VISIBLE : View.GONE);
            chipAspectRatio.setEnabled(state.isActive());
            chipAspectRatio.setText(state.isFillScreen() ? R.string.aspect_fill : R.string.aspect_fit);

            if (!isAudio && mode == CastMode.DLNA_PUSH && state.isActive()) {
                tvModeHint.setText(R.string.dlna_remote_helper);
                tvModeHint.setVisibility(View.VISIBLE);
            } else {
                tvModeHint.setVisibility(View.GONE);
            }
        }

        // Volume row
        boolean holdOptimisticVolume = (SystemClock.elapsedRealtime() - lastHardwareVolumeKeyMs) < 1200L
                && state.getVolumePercent() >= 0;
        if (!isUserAdjustingVolume && !holdOptimisticVolume) {
            int vol = state.getVolumePercent();
            if (vol < 0) {
                seekBarVolume.setEnabled(false);
                btnMute.setEnabled(false);
                tvVolumePercent.setText(R.string.volume_unsupported);
                btnMute.setIconResource(R.drawable.ic_volume);
            } else {
                if (vol > 0) {
                    lastNonZeroVolume = vol;
                }
                seekBarVolume.setEnabled(state.isActive());
                btnMute.setEnabled(state.isActive());
                seekBarVolume.setProgress(vol);
                tvVolumePercent.setText(vol + "%");
                btnMute.setIconResource(vol == 0 ? R.drawable.ic_volume_off : R.drawable.ic_volume);
            }
        }
    }

    private void refreshTelemetry() {
        if (castService == null || tvLiveTelemetry == null) {
            return;
        }
        CastMode mode = latestPlaybackState != null ? latestPlaybackState.getMode() : castService.getSelectedMode();
        if (mode == CastMode.MIRACAST_SPLIT) {
            List<Display> displays = castService.getMiracastDisplays();
            if (displays != null && !displays.isEmpty()) {
                Display d = displays.get(0);
                String name = d.getName() != null ? d.getName() : "Wireless Display";
                Display.Mode dMode = d.getMode();
                tvLiveTelemetry.setText(String.format(
                        Locale.US, "%s · %dx%d", name, dMode.getPhysicalWidth(), dMode.getPhysicalHeight()));
            } else {
                tvLiveTelemetry.setText(R.string.miracast_no_display);
            }
        } else {
            int clients = castService.getActiveHttpConnections();
            double mbServed = castService.getBytesServed() / (1024.0 * 1024.0);
            tvLiveTelemetry.setText(String.format(
                    Locale.US, "Clients: %d · %.1f MB streamed", clients, mbServed));
        }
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

    private void showQueueBottomSheet() {
        if (castService == null) {
            return;
        }
        if (queueSheetDialog == null) {
            queueSheetDialog = new BottomSheetDialog(this);
            View content = LayoutInflater.from(this).inflate(R.layout.bottom_sheet_queue, null, false);
            tvQueueSheetHeader = content.findViewById(R.id.tvQueueSheetHeader);
            tvQueueSheetEmpty = content.findViewById(R.id.tvQueueSheetEmpty);
            lvQueueSheet = content.findViewById(R.id.lvQueueSheet);
            MaterialButton btnClose = content.findViewById(R.id.btnCloseQueueSheet);
            btnClose.setOnClickListener(v -> queueSheetDialog.dismiss());

            queueSheetAdapter = new QueueSheetAdapter();
            lvQueueSheet.setAdapter(queueSheetAdapter);
            lvQueueSheet.setOnItemClickListener((parent, view, position, id) -> {
                if (castService != null && position >= 0 && position < sheetQueueItems.size()) {
                    String err = castService.playQueueIndex(position, true);
                    if (err != null) {
                        Toast.makeText(NowPlayingActivity.this, err, Toast.LENGTH_SHORT).show();
                    } else {
                        queueSheetDialog.dismiss();
                    }
                }
            });
            queueSheetDialog.setContentView(content);
        }
        refreshQueueBottomSheet(castService.getQueue(), castService.getCurrentQueueIndex());
        queueSheetDialog.show();
    }

    private void refreshQueueBottomSheet(List<MediaItem> queue, int currentIndex) {
        if (queueSheetDialog == null || queueSheetAdapter == null) {
            return;
        }
        sheetQueueItems.clear();
        if (queue != null) {
            sheetQueueItems.addAll(queue);
        }
        sheetCurrentIndex = currentIndex;

        QueueMediaFilter filter = castService != null
                ? castService.getActiveQueueFilter()
                : latestPlaybackState.getQueueMediaFilter();
        tvQueueSheetHeader.setText(getString(
                R.string.queue_sheet_title_fmt, filter.getLabel(), sheetQueueItems.size()));
        tvQueueSheetEmpty.setVisibility(sheetQueueItems.isEmpty() ? View.VISIBLE : View.GONE);
        lvQueueSheet.setVisibility(sheetQueueItems.isEmpty() ? View.GONE : View.VISIBLE);
        queueSheetAdapter.notifyDataSetChanged();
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

    private static String formatSpeed(float speed) {
        if (Math.abs(speed - 0.75f) < 0.05f) return "0.75x";
        if (Math.abs(speed - 1.25f) < 0.05f) return "1.25x";
        if (Math.abs(speed - 1.5f) < 0.05f) return "1.5x";
        if (Math.abs(speed - 2.0f) < 0.05f) return "2.0x";
        return String.format(Locale.US, "%.1fx", speed);
    }

    @Override
    public void onPlaybackStateUpdated(PlaybackState state) {
        if (castService != null) {
            MediaItem serviceItem = castService.getCurrentMediaItem();
            if (serviceItem != currentItem) {
                currentItem = serviceItem;
                renderItemMetadata(currentItem, state != null ? state : latestPlaybackState);
            }
        }
        renderPlaybackState(state);
    }

    @Override
    public void onSecondaryDisplaysUpdated(List<Display> displays) {
        refreshTelemetry();
    }

    @Override
    public void onQueueUpdated(List<MediaItem> queue, int currentIndex) {
        if (castService != null) {
            MediaItem serviceItem = castService.getCurrentMediaItem();
            if (serviceItem != currentItem) {
                currentItem = serviceItem;
                renderItemMetadata(currentItem, latestPlaybackState);
            }
        }
        if (queueSheetDialog != null && queueSheetDialog.isShowing()) {
            refreshQueueBottomSheet(queue, currentIndex);
        }
    }

    @Override
    public void onServiceToast(String message) {
        if (message != null && !message.isEmpty()) {
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
        }
    }

    private final class QueueSheetAdapter extends BaseAdapter {

        private final LayoutInflater inflater = LayoutInflater.from(NowPlayingActivity.this);

        @Override
        public int getCount() {
            return sheetQueueItems.size();
        }

        @Override
        public MediaItem getItem(int position) {
            return sheetQueueItems.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            SheetViewHolder holder;
            if (convertView == null) {
                convertView = inflater.inflate(R.layout.item_player_queue_entry, parent, false);
                holder = new SheetViewHolder(convertView);
                convertView.setTag(holder);
            } else {
                holder = (SheetViewHolder) convertView.getTag();
            }

            MediaItem item = getItem(position);
            boolean isCurrent = (position == sheetCurrentIndex);

            holder.tvIndex.setText((position + 1) + ".");
            holder.tvTitle.setText(item.getDisplayName());

            MediaType type = item.getMediaType();
            if (type == MediaType.AUDIO) {
                holder.ivType.setImageResource(R.drawable.ic_music);
            } else if (type == MediaType.IMAGE) {
                holder.ivType.setImageResource(R.drawable.ic_photo);
            } else {
                holder.ivType.setImageResource(R.drawable.ic_movie);
            }

            if (isCurrent) {
                holder.tvPlaying.setText(type == MediaType.IMAGE
                        ? R.string.viewing_badge
                        : R.string.playing_badge);
                holder.tvPlaying.setVisibility(View.VISIBLE);
            } else {
                holder.tvPlaying.setVisibility(View.GONE);
            }
            styleRowCard(holder.card, isCurrent);

            holder.btnMoveUp.setEnabled(position > 0);
            holder.btnMoveUp.setAlpha(position > 0 ? 1.0f : 0.35f);
            holder.btnMoveUp.setOnClickListener(v -> {
                if (castService != null && position > 0) {
                    castService.moveQueueItem(position, position - 1);
                }
            });

            boolean canMoveDown = position + 1 < sheetQueueItems.size();
            holder.btnMoveDown.setEnabled(canMoveDown);
            holder.btnMoveDown.setAlpha(canMoveDown ? 1.0f : 0.35f);
            holder.btnMoveDown.setOnClickListener(v -> {
                if (castService != null && position + 1 < sheetQueueItems.size()) {
                    castService.moveQueueItem(position, position + 1);
                }
            });

            holder.btnRemove.setOnClickListener(v -> {
                if (castService != null) {
                    castService.removeQueueItem(position);
                }
            });

            return convertView;
        }

        private void styleRowCard(MaterialCardView card, boolean selected) {
            int primary = MaterialColors.getColor(
                    card, com.google.android.material.R.attr.colorPrimary, Color.BLUE);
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
    }

    private static final class SheetViewHolder {
        final MaterialCardView card;
        final TextView tvIndex;
        final ImageView ivType;
        final TextView tvTitle;
        final TextView tvPlaying;
        final MaterialButton btnMoveUp;
        final MaterialButton btnMoveDown;
        final MaterialButton btnRemove;

        SheetViewHolder(View root) {
            card = root.findViewById(R.id.cardSheetQueueItem);
            tvIndex = root.findViewById(R.id.tvSheetQueueIndex);
            ivType = root.findViewById(R.id.ivSheetQueueType);
            tvTitle = root.findViewById(R.id.tvSheetQueueTitle);
            tvPlaying = root.findViewById(R.id.tvSheetQueuePlaying);
            btnMoveUp = root.findViewById(R.id.btnSheetMoveUp);
            btnMoveDown = root.findViewById(R.id.btnSheetMoveDown);
            btnRemove = root.findViewById(R.id.btnSheetRemove);
        }
    }
}
