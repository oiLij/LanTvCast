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
import com.oilij.lantvcast.util.MediaUriHelper;
import com.oilij.lantvcast.util.StoragePermissionHelper;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

public final class LocalMediaBrowserActivity extends AppCompatActivity {

    public static final String EXTRA_SELECTED_PATHS = "selected_paths";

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

    private File rootDir;
    private File currentDir;
    private MediaType activeFilter = null; // null = All
    private final Set<String> selectedPaths = new LinkedHashSet<>();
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
    private LinearProgressIndicator progressBrowserScan;
    private ListView lvBrowserEntries;
    private TextView tvEmptyDir;
    private MaterialButton btnAddThisFolder;
    private MaterialButton btnToggleSelectAll;
    private MaterialButton btnAddSelected;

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
                activeFilter = MediaType.fromString(savedFilter);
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
        outState.putString(STATE_FILTER_NAME, activeFilter != null ? activeFilter.name() : "");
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
        progressBrowserScan = findViewById(R.id.progressBrowserScan);
        lvBrowserEntries = findViewById(R.id.lvBrowserEntries);
        tvEmptyDir = findViewById(R.id.tvEmptyDir);
        btnAddThisFolder = findViewById(R.id.btnAddThisFolder);
        btnToggleSelectAll = findViewById(R.id.btnToggleSelectAll);
        btnAddSelected = findViewById(R.id.btnAddSelected);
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

        LayoutInflater inflater = LayoutInflater.from(this);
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
        if (activeFilter == null) {
            chipGroupFilter.check(R.id.chipFilterAll);
        } else if (activeFilter == MediaType.VIDEO) {
            chipGroupFilter.check(R.id.chipFilterVideo);
        } else if (activeFilter == MediaType.AUDIO) {
            chipGroupFilter.check(R.id.chipFilterAudio);
        } else {
            chipGroupFilter.check(R.id.chipFilterPhotos);
        }

        chipGroupFilter.setOnCheckedStateChangeListener((group, checkedIds) -> {
            if (checkedIds.isEmpty()) {
                return;
            }
            int id = checkedIds.get(0);
            MediaType nextFilter = null;
            if (id == R.id.chipFilterVideo) {
                nextFilter = MediaType.VIDEO;
            } else if (id == R.id.chipFilterAudio) {
                nextFilter = MediaType.AUDIO;
            } else if (id == R.id.chipFilterPhotos) {
                nextFilter = MediaType.IMAGE;
            }
            if (nextFilter != activeFilter) {
                activeFilter = nextFilter;
                loadDirectory(currentDir);
            }
        });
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
                toggleFileSelection(entry.path);
            }
        });

        btnAddThisFolder.setOnClickListener(v -> addCurrentFolderAndFinish());
        btnToggleSelectAll.setOnClickListener(v -> toggleSelectAllOrClear());
        btnAddSelected.setOnClickListener(v -> finishWithPaths(new ArrayList<>(selectedPaths)));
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
        final MediaType filterSnapshot = activeFilter;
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
                            if (filterSnapshot == null || type == filterSnapshot) {
                                fileEntries.add(new BrowserEntry(child, false, type, child.length()));
                            }
                        }
                    }
                }
            }

            folderEntries.sort((a, b) -> MediaUriHelper.compareNaturalStrings(
                    a.file.getName(), b.file.getName()));
            fileEntries.sort((a, b) -> MediaUriHelper.compareNaturalStrings(
                    a.file.getName(), b.file.getName()));

            List<BrowserEntry> combined = new ArrayList<>(folderEntries.size() + fileEntries.size());
            combined.addAll(folderEntries);
            combined.addAll(fileEntries);

            runOnUiThread(() -> {
                if (dirLoadGen.get() != gen) {
                    return;
                }
                progressBrowserScan.setVisibility(View.GONE);
                displayedEntries.clear();
                displayedEntries.addAll(combined);
                adapter.notifyDataSetChanged();
                lvBrowserEntries.setSelection(0);
                tvEmptyDir.setVisibility(combined.isEmpty() ? View.VISIBLE : View.GONE);
                updateActionButtons();
            });
        });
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
        updateActionButtons();
    }

    private void quickAddFolder(File folder) {
        if (folder == null || !folder.isDirectory()) {
            return;
        }
        progressBrowserScan.setVisibility(View.VISIBLE);
        MediaUriHelper.scanLocalFolderAsync(folder, activeFilter, new MediaUriHelper.FolderScanCallback() {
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
                int addedCount = 0;
                for (MediaItem item : items) {
                    if (item != null && item.getVideoUri() != null && item.getVideoUri().getPath() != null) {
                        if (selectedPaths.add(item.getVideoUri().getPath())) {
                            addedCount++;
                        }
                    }
                }
                adapter.notifyDataSetChanged();
                updateActionButtons();
                Toast.makeText(
                        LocalMediaBrowserActivity.this,
                        getString(R.string.quick_added_folder_fmt, addedCount, folder.getName(), selectedPaths.size()),
                        Toast.LENGTH_SHORT).show();
            }

            @Override
            public void onScanError(String message) {
                progressBrowserScan.setVisibility(View.GONE);
                Toast.makeText(LocalMediaBrowserActivity.this, message, Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void addCurrentFolderAndFinish() {
        if (currentDir == null || !currentDir.isDirectory()) {
            return;
        }
        progressBrowserScan.setVisibility(View.VISIBLE);
        btnAddThisFolder.setEnabled(false);
        MediaUriHelper.scanLocalFolderAsync(currentDir, activeFilter, new MediaUriHelper.FolderScanCallback() {
            @Override
            public void onScanComplete(List<MediaItem> items) {
                progressBrowserScan.setVisibility(View.GONE);
                btnAddThisFolder.setEnabled(true);
                Set<String> merged = new LinkedHashSet<>(selectedPaths);
                if (items != null) {
                    for (MediaItem item : items) {
                        if (item != null && item.getVideoUri() != null && item.getVideoUri().getPath() != null) {
                            merged.add(item.getVideoUri().getPath());
                        }
                    }
                }
                if (merged.isEmpty()) {
                    Toast.makeText(
                            LocalMediaBrowserActivity.this,
                            R.string.no_media_in_current_folder,
                            Toast.LENGTH_SHORT).show();
                    return;
                }
                finishWithPaths(new ArrayList<>(merged));
            }

            @Override
            public void onScanError(String message) {
                progressBrowserScan.setVisibility(View.GONE);
                btnAddThisFolder.setEnabled(true);
                Toast.makeText(LocalMediaBrowserActivity.this, message, Toast.LENGTH_SHORT).show();
            }
        });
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
        updateActionButtons();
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

    private void updateActionButtons() {
        int count = selectedPaths.size();
        btnAddSelected.setEnabled(count > 0);
        btnAddSelected.setText(count > 0
                ? getString(R.string.add_selected_fmt, count)
                : getString(R.string.add_selected_zero));

        List<BrowserEntry> fileEntries = getDisplayedFileEntries();
        boolean showClear = areAllDisplayedFilesSelected(fileEntries)
                || (fileEntries.isEmpty() && count > 0);
        btnToggleSelectAll.setText(showClear
                ? R.string.clear_selection
                : R.string.select_all_in_folder);
        btnToggleSelectAll.setEnabled(!fileEntries.isEmpty() || count > 0);
    }

    private void finishWithPaths(ArrayList<String> paths) {
        Intent data = new Intent();
        data.putStringArrayListExtra(EXTRA_SELECTED_PATHS, paths);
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
