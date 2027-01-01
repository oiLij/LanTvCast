package com.oilij.lantvcast.ui;

import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Environment;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.oilij.lantvcast.R;
import com.oilij.lantvcast.model.MediaItem;
import com.oilij.lantvcast.model.MediaType;
import com.oilij.lantvcast.model.QueueMediaFilter;
import com.oilij.lantvcast.prefs.CastPrefs;
import com.oilij.lantvcast.util.MediaUriHelper;
import com.oilij.lantvcast.util.StoragePermissionHelper;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

public final class LocalMediaBrowserActivity extends AppCompatActivity {

    public static final String EXTRA_SELECTED_PATHS = "selected_paths";
    public static final String EXTRA_QUEUE_FILTER = "queue_filter";
    public static final String EXTRA_START_INDEX = "start_index";
    public static final String EXTRA_REPLACE_QUEUE = "replace_queue";
    public static final String EXTRA_START_IMMEDIATELY = "start_immediately";

    private static final String STATE_CURRENT_PATH = "state_current_path";
    private static final String STATE_SELECTED_PATHS = "state_selected_paths";
    private static final String STATE_FILTER_NAME = "state_filter_name";

    private static final class BrowserEntry {
        final File file;
        final boolean isDirectory;
        final MediaType mediaType;
        final long sizeBytes;
        final String path;

        BrowserEntry(File file, boolean isDirectory, MediaType mediaType, long sizeBytes) {
            this.file = file;
            this.isDirectory = isDirectory;
            this.mediaType = mediaType;
            this.sizeBytes = sizeBytes;
            this.path = file.getAbsolutePath();
        }
    }

    private static final class QuickJump {
        final String label;
        final File dir;
        Chip chip;

        QuickJump(String label, File dir) {
            this.label = label;
            this.dir = dir;
        }
    }

    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "LanTvCast-LocalBrowser");
        t.setDaemon(true);
        return t;
    });
    private final AtomicLong dirLoadGen = new AtomicLong(0L);

    private CastPrefs prefs;
    private File rootDir;
    private File currentDir;
    private QueueMediaFilter activeFilter = QueueMediaFilter.ALL;
    private boolean suppressChipCallback = false;

    private final Set<String> selectedPaths = new LinkedHashSet<>();
    private final List<BrowserEntry> currentFolderFolders = new ArrayList<>();
    private final List<BrowserEntry> currentFolderDirectFiles = new ArrayList<>();
    private final List<MediaItem> currentFolderAllItems = new ArrayList<>();
    private final List<BrowserEntry> displayedEntries = new ArrayList<>();
    private final List<QuickJump> quickJumps = new ArrayList<>();

    private View layoutBrowserRoot;
    private View layoutBrowserHeader;
    private View layoutBrowserBottomBar;
    private MaterialButton btnCloseBrowser;
    private MaterialButton btnUpDir;
    private TextView tvBreadcrumb;
    private ChipGroup chipGroupQuickJumps;
    private ChipGroup chipGroupFilter;
    private Chip chipFilterAll;
    private Chip chipFilterVideo;
    private Chip chipFilterAudio;
    private Chip chipFilterPhotos;
    private TextView tvFilterZeroWarning;
    private LinearProgressIndicator progressBrowserScan;
    private ListView lvBrowserEntries;
    private TextView tvEmptyDir;
    private MaterialButton btnToggleSelectAll;
    private MaterialButton btnAddToQueue;
    private MaterialButton btnPlayFolder;

    private BrowserAdapter adapter;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_local_browser);
        configureSystemBarIcons();

        if (!StoragePermissionHelper.hasAllFilesAccess(this)) {
            Toast.makeText(this, R.string.storage_access_needed_toast, Toast.LENGTH_SHORT).show();
            setResult(RESULT_CANCELED);
            finish();
            return;
        }

        prefs = new CastPrefs(this);
        activeFilter = prefs.getQueueMediaFilter();

        File ext = Environment.getExternalStorageDirectory();
        rootDir = (ext != null && ext.exists()) ? ext : new File("/storage/emulated/0");
        currentDir = rootDir;

        if (savedInstanceState != null) {
            ArrayList<String> savedSel = savedInstanceState.getStringArrayList(STATE_SELECTED_PATHS);
            if (savedSel != null) {
                selectedPaths.addAll(savedSel);
            }
            String savedFilter = savedInstanceState.getString(STATE_FILTER_NAME, "");
            if (!savedFilter.isEmpty()) {
                activeFilter = QueueMediaFilter.fromId(savedFilter);
            }
            String savedDir = savedInstanceState.getString(STATE_CURRENT_PATH, "");
            if (!savedDir.isEmpty()) {
                File candidate = new File(savedDir);
                if (candidate.exists() && candidate.isDirectory()) {
                    currentDir = candidate;
                }
            }
        }

        bindViews();
        applyWindowInsets();
        setupQuickJumps();
        setupFilterChips();
        wireListeners();
        setupBackNavigation();

        adapter = new BrowserAdapter();
        lvBrowserEntries.setAdapter(adapter);

        loadDirectory(currentDir);
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        if (currentDir != null) {
            outState.putString(STATE_CURRENT_PATH, currentDir.getAbsolutePath());
        }
        outState.putStringArrayList(STATE_SELECTED_PATHS, new ArrayList<>(selectedPaths));
        outState.putString(STATE_FILTER_NAME, activeFilter.name());
    }

    @Override
    protected void onDestroy() {
        ioExecutor.shutdownNow();
        super.onDestroy();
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
        layoutBrowserRoot = findViewById(R.id.layoutBrowserRoot);
        layoutBrowserHeader = findViewById(R.id.layoutBrowserHeader);
        layoutBrowserBottomBar = findViewById(R.id.layoutBrowserBottomBar);
        btnCloseBrowser = findViewById(R.id.btnCloseBrowser);
        btnUpDir = findViewById(R.id.btnUpDir);
        tvBreadcrumb = findViewById(R.id.tvBreadcrumb);
        chipGroupQuickJumps = findViewById(R.id.chipGroupQuickJumps);
        chipGroupFilter = findViewById(R.id.chipGroupFilter);
        chipFilterAll = findViewById(R.id.chipFilterAll);
        chipFilterVideo = findViewById(R.id.chipFilterVideo);
        chipFilterAudio = findViewById(R.id.chipFilterAudio);
        chipFilterPhotos = findViewById(R.id.chipFilterPhotos);
        tvFilterZeroWarning = findViewById(R.id.tvFilterZeroWarning);
        progressBrowserScan = findViewById(R.id.progressBrowserScan);
        lvBrowserEntries = findViewById(R.id.lvBrowserEntries);
        tvEmptyDir = findViewById(R.id.tvEmptyDir);
        btnToggleSelectAll = findViewById(R.id.btnToggleSelectAll);
        btnAddToQueue = findViewById(R.id.btnAddToQueue);
        btnPlayFolder = findViewById(R.id.btnPlayFolder);
    }

    private void applyWindowInsets() {
        if (layoutBrowserRoot == null || layoutBrowserHeader == null || layoutBrowserBottomBar == null) {
            return;
        }
        final int headerBaseLeft = layoutBrowserHeader.getPaddingLeft();
        final int headerBaseTop = layoutBrowserHeader.getPaddingTop();
        final int headerBaseRight = layoutBrowserHeader.getPaddingRight();
        final int headerBaseBottom = layoutBrowserHeader.getPaddingBottom();

        final int bottomBaseLeft = layoutBrowserBottomBar.getPaddingLeft();
        final int bottomBaseTop = layoutBrowserBottomBar.getPaddingTop();
        final int bottomBaseRight = layoutBrowserBottomBar.getPaddingRight();
        final int bottomBaseBottom = layoutBrowserBottomBar.getPaddingBottom();

        final int listBaseLeft = lvBrowserEntries.getPaddingLeft();
        final int listBaseTop = lvBrowserEntries.getPaddingTop();
        final int listBaseRight = lvBrowserEntries.getPaddingRight();
        final int listBaseBottom = lvBrowserEntries.getPaddingBottom();

        ViewCompat.setOnApplyWindowInsetsListener(layoutBrowserRoot, (v, windowInsets) -> {
            Insets insets = windowInsets.getInsets(
                    WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            layoutBrowserHeader.setPadding(
                    headerBaseLeft + insets.left,
                    headerBaseTop + insets.top,
                    headerBaseRight + insets.right,
                    headerBaseBottom);
            lvBrowserEntries.setPadding(
                    listBaseLeft + insets.left,
                    listBaseTop,
                    listBaseRight + insets.right,
                    listBaseBottom);
            layoutBrowserBottomBar.setPadding(
                    bottomBaseLeft + insets.left,
                    bottomBaseTop,
                    bottomBaseRight + insets.right,
                    bottomBaseBottom + insets.bottom);
            return WindowInsetsCompat.CONSUMED;
        });
        ViewCompat.requestApplyInsets(layoutBrowserRoot);
    }

    private void setupQuickJumps() {
        quickJumps.clear();
        chipGroupQuickJumps.removeAllViews();

        List<QuickJump> candidates = new ArrayList<>();
        candidates.add(new QuickJump("/0", rootDir));
        candidates.add(new QuickJump("Download", new File(rootDir, "Download")));
        candidates.add(new QuickJump("Movies", new File(rootDir, "Movies")));
        candidates.add(new QuickJump("Music", new File(rootDir, "Music")));
        candidates.add(new QuickJump("DCIM", new File(rootDir, "DCIM")));
        candidates.add(new QuickJump("Pictures", new File(rootDir, "Pictures")));

        for (QuickJump qj : candidates) {
            if (qj.dir != null && qj.dir.exists() && qj.dir.isDirectory()) {
                Chip chip = new Chip(this);
                chip.setText(qj.label);
                chip.setCheckable(true);
                chip.setClickable(true);
                chip.setEnsureMinTouchTargetSize(false);
                chip.setOnClickListener(v -> loadDirectory(qj.dir));
                qj.chip = chip;
                quickJumps.add(qj);
                chipGroupQuickJumps.addView(chip);
            }
        }
    }

    private void setupFilterChips() {
        applyCheckedFilterChip();
        chipGroupFilter.setOnCheckedStateChangeListener((group, checkedIds) -> {
            if (suppressChipCallback || checkedIds.isEmpty()) {
                return;
            }
            int id = checkedIds.get(0);
            QueueMediaFilter nextFilter = QueueMediaFilter.ALL;
            if (id == R.id.chipFilterVideo) {
                nextFilter = QueueMediaFilter.VIDEOS_ONLY;
            } else if (id == R.id.chipFilterAudio) {
                nextFilter = QueueMediaFilter.AUDIO_ONLY;
            } else if (id == R.id.chipFilterPhotos) {
                nextFilter = QueueMediaFilter.PHOTOS_ONLY;
            }
            if (nextFilter != activeFilter) {
                activeFilter = nextFilter;
                prefs.setQueueMediaFilter(activeFilter);
                rebuildDisplayedEntries();
                updateFilterChipsAndActionButtons();
            }
        });
    }

    private void applyCheckedFilterChip() {
        suppressChipCallback = true;
        if (activeFilter == QueueMediaFilter.VIDEOS_ONLY) {
            chipGroupFilter.check(R.id.chipFilterVideo);
        } else if (activeFilter == QueueMediaFilter.AUDIO_ONLY) {
            chipGroupFilter.check(R.id.chipFilterAudio);
        } else if (activeFilter == QueueMediaFilter.PHOTOS_ONLY) {
            chipGroupFilter.check(R.id.chipFilterPhotos);
        } else {
            chipGroupFilter.check(R.id.chipFilterAll);
        }
        suppressChipCallback = false;
    }

    private void wireListeners() {
        btnCloseBrowser.setOnClickListener(v -> {
            setResult(RESULT_CANCELED);
            finish();
        });

        btnUpDir.setOnClickListener(v -> navigateUp());

        lvBrowserEntries.setOnItemClickListener((parent, view, position, id) -> {
            if (position < 0 || position >= displayedEntries.size()) {
                return;
            }
            BrowserEntry entry = displayedEntries.get(position);
            if (entry.isDirectory) {
                loadDirectory(entry.file);
            } else {
                playSingleFileInFolder(entry);
            }
        });

        btnToggleSelectAll.setOnClickListener(v -> toggleSelectAllOrClear());
        btnAddToQueue.setOnClickListener(v -> commitSelection(false));
        btnPlayFolder.setOnClickListener(v -> commitSelection(true));
    }

    private void setupBackNavigation() {
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (!isAtRoot(currentDir)) {
                    navigateUp();
                } else {
                    setResult(RESULT_CANCELED);
                    finish();
                }
            }
        });
    }

    private void navigateUp() {
        if (currentDir == null || isAtRoot(currentDir)) {
            return;
        }
        File parent = currentDir.getParentFile();
        if (parent != null && parent.exists() && parent.isDirectory()) {
            loadDirectory(parent);
        } else {
            loadDirectory(rootDir);
        }
    }

    private boolean isAtRoot(File dir) {
        if (dir == null || rootDir == null) {
            return true;
        }
        return canonicalPath(dir).equals(canonicalPath(rootDir)) || dir.getParentFile() == null;
    }

    private void loadDirectory(File targetDir) {
        if (targetDir == null || !targetDir.exists() || !targetDir.isDirectory()) {
            return;
        }
        currentDir = targetDir;
        updateHeaderUi();

        final long gen = dirLoadGen.incrementAndGet();
        progressBrowserScan.setVisibility(View.VISIBLE);

        ioExecutor.execute(() -> {
            List<BrowserEntry> folderEntries = new ArrayList<>();
            List<BrowserEntry> fileEntries = new ArrayList<>();
            File[] children = targetDir.listFiles();
            if (children != null) {
                for (File child : children) {
                    String name = child.getName();
                    if (name.isEmpty() || name.startsWith(".")) {
                        continue;
                    }
                    if (child.isDirectory()) {
                        if (!MediaUriHelper.shouldSkipLocalDirectory(child)) {
                            folderEntries.add(new BrowserEntry(child, true, null, 0L));
                        }
                    } else if (child.isFile() && child.canRead()) {
                        if (MediaItem.isSupportedMediaFile(name, null)) {
                            MediaType type = MediaItem.resolveMediaType(name, null);
                            fileEntries.add(new BrowserEntry(child, false, type, child.length()));
                        }
                    }
                }
            }

            folderEntries.sort((a, b) -> MediaUriHelper.compareNaturalStrings(
                    a.file.getName(), b.file.getName()));
            fileEntries.sort((a, b) -> MediaUriHelper.compareNaturalStrings(
                    a.file.getName(), b.file.getName()));

            List<MediaItem> recursiveItems = MediaUriHelper.scanLocalFolder(targetDir, null);

            runOnUiThread(() -> {
                if (dirLoadGen.get() != gen) {
                    return;
                }
                progressBrowserScan.setVisibility(View.GONE);
                currentFolderFolders.clear();
                currentFolderFolders.addAll(folderEntries);
                currentFolderDirectFiles.clear();
                currentFolderDirectFiles.addAll(fileEntries);
                currentFolderAllItems.clear();
                currentFolderAllItems.addAll(recursiveItems);

                rebuildDisplayedEntries();
                lvBrowserEntries.setSelection(0);
                updateFilterChipsAndActionButtons();
            });
        });
    }

    private void rebuildDisplayedEntries() {
        displayedEntries.clear();
        displayedEntries.addAll(currentFolderFolders);
        for (BrowserEntry entry : currentFolderDirectFiles) {
            if (activeFilter.matchesFile(entry.file.getName(), null)) {
                displayedEntries.add(entry);
            }
        }
        adapter.notifyDataSetChanged();

        if (displayedEntries.isEmpty()) {
            boolean hasHiddenOtherTypes = !currentFolderAllItems.isEmpty() || !currentFolderDirectFiles.isEmpty();
            tvEmptyDir.setText(hasHiddenOtherTypes
                    ? R.string.zero_matching_hint
                    : R.string.browser_empty_dir);
            tvEmptyDir.setVisibility(View.VISIBLE);
        } else {
            tvEmptyDir.setVisibility(View.GONE);
        }
    }

    private void updateHeaderUi() {
        boolean atRoot = isAtRoot(currentDir);
        btnUpDir.setEnabled(!atRoot);
        tvBreadcrumb.setText(buildBreadcrumbText(currentDir));

        String curCanonical = canonicalPath(currentDir);
        for (QuickJump qj : quickJumps) {
            if (qj.chip != null) {
                qj.chip.setChecked(curCanonical.equals(canonicalPath(qj.dir)));
            }
        }
    }

    private String buildBreadcrumbText(File dir) {
        if (dir == null) {
            return "Internal";
        }
        String rootPath = canonicalPath(rootDir);
        String curPath = canonicalPath(dir);
        if (curPath.equals(rootPath)) {
            return "Internal";
        }
        if (curPath.startsWith(rootPath + File.separator)) {
            String rel = curPath.substring(rootPath.length() + 1);
            return "Internal / " + rel.replace(File.separator, " / ");
        }
        return curPath;
    }

    private void toggleFileSelection(String path) {
        if (selectedPaths.contains(path)) {
            selectedPaths.remove(path);
        } else {
            selectedPaths.add(path);
        }
        adapter.notifyDataSetChanged();
        updateFilterChipsAndActionButtons();
    }

    private void quickAddFolder(File folder) {
        if (folder == null || !folder.isDirectory()) {
            return;
        }
        progressBrowserScan.setVisibility(View.VISIBLE);
        MediaUriHelper.scanLocalFolderAsync(folder, null, new MediaUriHelper.FolderScanCallback() {
            @Override
            public void onScanComplete(List<MediaItem> items) {
                progressBrowserScan.setVisibility(View.GONE);
                if (items == null || items.isEmpty()) {
                    Toast.makeText(
                            LocalMediaBrowserActivity.this,
                            getString(R.string.no_media_in_folder_fmt, folder.getName()),
                            Toast.LENGTH_SHORT).show();
                    return;
                }
                int matchingAdded = 0;
                for (MediaItem item : items) {
                    if (item != null && item.getVideoUri() != null && item.getVideoUri().getPath() != null) {
                        if (selectedPaths.add(item.getVideoUri().getPath()) && activeFilter.matches(item)) {
                            matchingAdded++;
                        }
                    }
                }
                adapter.notifyDataSetChanged();
                updateFilterChipsAndActionButtons();
                int filteredTotal = getFilteredSelectedPaths().size();
                Toast.makeText(
                        LocalMediaBrowserActivity.this,
                        getString(R.string.quick_added_folder_fmt, matchingAdded, folder.getName(), filteredTotal),
                        Toast.LENGTH_SHORT).show();
            }

            @Override
            public void onScanError(String message) {
                progressBrowserScan.setVisibility(View.GONE);
                Toast.makeText(LocalMediaBrowserActivity.this, message, Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void playSingleFileInFolder(BrowserEntry tappedEntry) {
        if (tappedEntry == null || tappedEntry.isDirectory) {
            return;
        }
        if (!activeFilter.matchesFile(tappedEntry.file.getName(), null)) {
            Toast.makeText(this, R.string.zero_matching_items, Toast.LENGTH_SHORT).show();
            return;
        }
        prefs.setQueueMediaFilter(activeFilter);

        ArrayList<String> filteredPaths = new ArrayList<>();
        // Prefer direct matching files when staying in the current flat folder, or recursive items if present
        List<MediaItem> filteredItems = activeFilter.filter(currentFolderAllItems);
        for (MediaItem item : filteredItems) {
            if (item != null && item.getVideoUri() != null && item.getVideoUri().getPath() != null) {
                filteredPaths.add(item.getVideoUri().getPath());
            }
        }
        int startIndex = filteredPaths.indexOf(tappedEntry.path);
        if (startIndex < 0) {
            filteredPaths.clear();
            for (BrowserEntry entry : currentFolderDirectFiles) {
                if (activeFilter.matchesFile(entry.file.getName(), null)) {
                    filteredPaths.add(entry.path);
                }
            }
            startIndex = filteredPaths.indexOf(tappedEntry.path);
        }
        if (startIndex < 0) {
            filteredPaths.clear();
            filteredPaths.add(tappedEntry.path);
            startIndex = 0;
        }
        finishWithResult(filteredPaths, startIndex, true, true);
    }

    private void commitSelection(boolean startImmediately) {
        prefs.setQueueMediaFilter(activeFilter);

        ArrayList<String> pathsToReturn;
        boolean replaceQueue;
        if (!selectedPaths.isEmpty()) {
            pathsToReturn = getFilteredSelectedPaths();
            replaceQueue = startImmediately;
        } else {
            pathsToReturn = getFilteredCurrentFolderPaths();
            replaceQueue = startImmediately;
        }

        if (pathsToReturn.isEmpty()) {
            Toast.makeText(this, R.string.zero_matching_items, Toast.LENGTH_SHORT).show();
            return;
        }
        finishWithResult(pathsToReturn, 0, replaceQueue, startImmediately);
    }

    private ArrayList<String> getFilteredSelectedPaths() {
        ArrayList<String> result = new ArrayList<>();
        for (String path : selectedPaths) {
            if (path == null || path.isEmpty()) {
                continue;
            }
            File f = new File(path);
            if (f.exists() && f.isFile() && activeFilter.matchesFile(f.getName(), null)) {
                result.add(path);
            }
        }
        result.sort((p1, p2) -> MediaUriHelper.compareNaturalStrings(
                new File(p1).getName(), new File(p2).getName()));
        return result;
    }

    private ArrayList<String> getFilteredCurrentFolderPaths() {
        List<MediaItem> filtered = activeFilter.filter(currentFolderAllItems);
        ArrayList<String> result = new ArrayList<>(filtered.size());
        for (MediaItem item : filtered) {
            if (item != null && item.getVideoUri() != null && item.getVideoUri().getPath() != null) {
                result.add(item.getVideoUri().getPath());
            }
        }
        return result;
    }

    private void toggleSelectAllOrClear() {
        List<BrowserEntry> fileEntries = getDisplayedFileEntries();
        boolean allCurrentSelected = areAllDisplayedFilesSelected(fileEntries);
        if (allCurrentSelected || (fileEntries.isEmpty() && !selectedPaths.isEmpty())) {
            selectedPaths.clear();
        } else {
            for (BrowserEntry entry : fileEntries) {
                selectedPaths.add(entry.path);
            }
        }
        adapter.notifyDataSetChanged();
        updateFilterChipsAndActionButtons();
    }

    private List<BrowserEntry> getDisplayedFileEntries() {
        List<BrowserEntry> files = new ArrayList<>();
        for (BrowserEntry entry : displayedEntries) {
            if (!entry.isDirectory) {
                files.add(entry);
            }
        }
        return files;
    }

    private boolean areAllDisplayedFilesSelected(List<BrowserEntry> fileEntries) {
        if (fileEntries.isEmpty()) {
            return false;
        }
        for (BrowserEntry entry : fileEntries) {
            if (!selectedPaths.contains(entry.path)) {
                return false;
            }
        }
        return true;
    }

    private void updateFilterChipsAndActionButtons() {
        int countAll = 0;
        int countVideo = 0;
        int countAudio = 0;
        int countPhotos = 0;

        if (!selectedPaths.isEmpty()) {
            for (String path : selectedPaths) {
                String name = new File(path).getName();
                if (QueueMediaFilter.ALL.matchesFile(name, null)) countAll++;
                if (QueueMediaFilter.VIDEOS_ONLY.matchesFile(name, null)) countVideo++;
                if (QueueMediaFilter.AUDIO_ONLY.matchesFile(name, null)) countAudio++;
                if (QueueMediaFilter.PHOTOS_ONLY.matchesFile(name, null)) countPhotos++;
            }
        } else {
            countAll = QueueMediaFilter.ALL.countMatching(currentFolderAllItems);
            countVideo = QueueMediaFilter.VIDEOS_ONLY.countMatching(currentFolderAllItems);
            countAudio = QueueMediaFilter.AUDIO_ONLY.countMatching(currentFolderAllItems);
            countPhotos = QueueMediaFilter.PHOTOS_ONLY.countMatching(currentFolderAllItems);
        }

        chipFilterAll.setText(QueueMediaFilter.ALL.formatCountLabel(countAll));
        chipFilterAll.setEnabled(countAll > 0);

        chipFilterVideo.setText(QueueMediaFilter.VIDEOS_ONLY.formatCountLabel(countVideo));
        chipFilterVideo.setEnabled(countVideo > 0);

        chipFilterAudio.setText(QueueMediaFilter.AUDIO_ONLY.formatCountLabel(countAudio));
        chipFilterAudio.setEnabled(countAudio > 0);

        chipFilterPhotos.setText(QueueMediaFilter.PHOTOS_ONLY.formatCountLabel(countPhotos));
        chipFilterPhotos.setEnabled(countPhotos > 0);

        applyCheckedFilterChip();

        int activeCount = getCountForFilter(activeFilter, countAll, countVideo, countAudio, countPhotos);
        tvFilterZeroWarning.setVisibility(activeCount == 0 ? View.VISIBLE : View.GONE);

        if (!selectedPaths.isEmpty()) {
            btnPlayFolder.setText(getString(R.string.play_selected_fmt, activeCount));
        } else {
            btnPlayFolder.setText(activeCount > 0
                    ? getString(R.string.play_folder_fmt, activeCount)
                    : getString(R.string.play_folder_zero));
        }
        btnAddToQueue.setEnabled(activeCount > 0);

        List<BrowserEntry> fileEntries = getDisplayedFileEntries();
        boolean showClear = areAllDisplayedFilesSelected(fileEntries)
                || (fileEntries.isEmpty() && !selectedPaths.isEmpty());
        btnToggleSelectAll.setText(showClear
                ? R.string.clear_selection
                : R.string.select_all_in_folder);
        btnToggleSelectAll.setEnabled(!fileEntries.isEmpty() || !selectedPaths.isEmpty());
    }

    private static int getCountForFilter(
            QueueMediaFilter filter,
            int countAll,
            int countVideo,
            int countAudio,
            int countPhotos) {
        if (filter == QueueMediaFilter.VIDEOS_ONLY) return countVideo;
        if (filter == QueueMediaFilter.AUDIO_ONLY) return countAudio;
        if (filter == QueueMediaFilter.PHOTOS_ONLY) return countPhotos;
        return countAll;
    }

    private void finishWithResult(
            ArrayList<String> paths,
            int startIndex,
            boolean replaceQueue,
            boolean startImmediately) {
        Intent data = new Intent();
        data.putStringArrayListExtra(EXTRA_SELECTED_PATHS, paths);
        data.putExtra(EXTRA_QUEUE_FILTER, activeFilter.name());
        data.putExtra(EXTRA_START_INDEX, Math.max(0, startIndex));
        data.putExtra(EXTRA_REPLACE_QUEUE, replaceQueue);
        data.putExtra(EXTRA_START_IMMEDIATELY, startImmediately);
        setResult(RESULT_OK, data);
        finish();
    }

    private static String canonicalPath(File file) {
        if (file == null) {
            return "";
        }
        try {
            return file.getCanonicalPath();
        } catch (IOException ex) {
            return file.getAbsolutePath();
        }
    }

    private final class BrowserAdapter extends BaseAdapter {

        private final LayoutInflater inflater = LayoutInflater.from(LocalMediaBrowserActivity.this);

        @Override
        public int getCount() {
            return displayedEntries.size();
        }

        @Override
        public BrowserEntry getItem(int position) {
            return displayedEntries.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            ViewHolder holder;
            if (convertView == null) {
                convertView = inflater.inflate(R.layout.item_browser_entry, parent, false);
                holder = new ViewHolder(convertView);
                convertView.setTag(holder);
            } else {
                holder = (ViewHolder) convertView.getTag();
            }

            BrowserEntry entry = getItem(position);
            holder.tvName.setText(entry.file.getName());

            if (entry.isDirectory) {
                holder.ivIcon.setImageResource(R.drawable.ic_folder);
                holder.tvMeta.setText(R.string.folder_label);
                holder.cbSelect.setVisibility(View.GONE);
                holder.cbSelect.setOnClickListener(null);
                holder.btnQuickAdd.setVisibility(View.VISIBLE);
                holder.btnQuickAdd.setOnClickListener(v -> quickAddFolder(entry.file));
                styleEntryCard(holder.card, false);
            } else {
                int iconRes = R.drawable.ic_movie;
                String typeLabel = "Video";
                if (entry.mediaType == MediaType.AUDIO) {
                    iconRes = R.drawable.ic_music;
                    typeLabel = "Audio";
                } else if (entry.mediaType == MediaType.IMAGE) {
                    iconRes = R.drawable.ic_photo;
                    typeLabel = "Photo";
                }
                holder.ivIcon.setImageResource(iconRes);
                holder.tvMeta.setText(String.format(
                        Locale.US, "%s · %s", MediaUriHelper.formatFileSize(entry.sizeBytes), typeLabel));
                holder.btnQuickAdd.setVisibility(View.GONE);
                holder.btnQuickAdd.setOnClickListener(null);
                holder.cbSelect.setVisibility(View.VISIBLE);
                boolean checked = selectedPaths.contains(entry.path);
                holder.cbSelect.setChecked(checked);
                holder.cbSelect.setOnClickListener(v -> toggleFileSelection(entry.path));
                styleEntryCard(holder.card, checked);
            }

            return convertView;
        }

        private void styleEntryCard(MaterialCardView card, boolean selected) {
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

    private static final class ViewHolder {
        final MaterialCardView card;
        final ImageView ivIcon;
        final TextView tvName;
        final TextView tvMeta;
        final MaterialButton btnQuickAdd;
        final MaterialCheckBox cbSelect;

        ViewHolder(View root) {
            card = root.findViewById(R.id.cardBrowserEntry);
            ivIcon = root.findViewById(R.id.ivEntryIcon);
            tvName = root.findViewById(R.id.tvEntryName);
            tvMeta = root.findViewById(R.id.tvEntryMeta);
            btnQuickAdd = root.findViewById(R.id.btnQuickAddFolder);
            cbSelect = root.findViewById(R.id.cbSelectFile);
        }
    }
}
