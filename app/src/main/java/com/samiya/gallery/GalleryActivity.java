package com.samiya.gallery;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.ImageDecoder;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.text.InputType;
import android.text.InputFilter;
import android.text.format.DateFormat;
import android.util.LruCache;
import android.util.Size;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.VideoView;

import java.io.File;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class GalleryActivity extends Activity {
    private static final int MEDIA_PICKER = 1;
    private static final int FOLDER_PICKER = 2;
    private static final int INK = 0xfffcf0ec;
    private static final int MUTED = 0xffd0adad;
    private static final int PEACH = 0xffffb299;
    private static final int GLASS = 0x344f343e;

    private static final ExecutorService STORAGE = Executors.newSingleThreadExecutor();
    private final ExecutorService images = Executors.newFixedThreadPool(2);
    private final LruCache<String, Bitmap> thumbs = new LruCache<>(20 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap image) { return image.getAllocationByteCount(); }
    };
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final StringBuilder pattern = new StringBuilder();
    private String firstPattern;
    private String screen = "";
    private String filter = "All";
    private volatile boolean unlocked;
    private boolean foreground;
    private boolean busy;
    private Runnable afterUnlock;
    private AlertDialog activeDialog;
    private LinearLayout page;
    private TextView patternDots;
    private VideoView player;
    private String importMessage = "";

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        showLock();
    }

    @Override protected void onStart() {
        super.onStart();
        foreground = true;
    }

    @Override protected void onStop() {
        foreground = false;
        if (activeDialog != null) activeDialog.dismiss();
        lock();
        super.onStop();
    }

    @Override protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        images.shutdownNow();
        super.onDestroy();
    }

    private void lock() {
        unlocked = false;
        firstPattern = null;
        showLock();
    }

    private void showLock() {
        pattern.setLength(0);
        boolean existing = Secrets.hasPattern(this);
        base("lock");
        scrollPage();
        page.setGravity(Gravity.CENTER);
        ImageView logo = logo(26);
        page.addView(logo, new LinearLayout.LayoutParams(dp(92), dp(92)));
        section("Samiya", 46, Typeface.BOLD, INK, 14).setGravity(Gravity.CENTER);
        section(existing ? "Volume lock" : firstPattern == null ? "Set your volume pattern" : "Repeat your pattern",
                20, Typeface.BOLD, PEACH, 10).setGravity(Gravity.CENTER);
        section(existing ? "Press your sequence on the physical volume buttons, then tap Unlock."
                        : "Use 8–16 presses on the physical volume buttons. Mix volume up and down.",
                15, Typeface.NORMAL, MUTED, 8).setGravity(Gravity.CENTER);
        patternDots = section("○", 18, Typeface.BOLD, PEACH, 14);
        patternDots.setGravity(Gravity.CENTER);
        LinearLayout actions = row(page, 12);
        actions.setGravity(Gravity.CENTER);
        actions.addView(action("Reset", () -> {
            pattern.setLength(0);
            patternDots.setText("○");
        }));
        actions.addView(action(existing ? "Unlock" : "Continue", this::submitPattern));
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        boolean up = event.getKeyCode() == KeyEvent.KEYCODE_VOLUME_UP;
        if ("lock".equals(screen) && (up || event.getKeyCode() == KeyEvent.KEYCODE_VOLUME_DOWN)) {
            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0 && pattern.length() < 16) {
                pattern.append(up ? 'U' : 'D');
                patternDots.setText(android.text.TextUtils.join("", java.util.Collections.nCopies(pattern.length(), "●")));
            }
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    private void submitPattern() {
        String attempt = pattern.toString();
        pattern.setLength(0);
        patternDots.setText("○");
        try {
            var prefs = Secrets.prefs(this);
            if (Secrets.hasPattern(this)) {
                long until = prefs.getLong("lockedUntil", 0);
                if (until > System.currentTimeMillis()) {
                    tell("Try again in " + ((until - System.currentTimeMillis() + 999) / 1000) + " seconds.");
                    return;
                }
                if (attempt.length() < 8 || !Secrets.checkPattern(this, attempt)) {
                    int failures = prefs.getInt("failedAttempts", 0) + 1;
                    long delay = failures < 5 ? 0 : Math.min(300_000L, 15_000L << Math.min(5, failures - 5));
                    prefs.edit().putInt("failedAttempts", failures)
                            .putLong("lockedUntil", System.currentTimeMillis() + delay).commit();
                    tell(delay == 0 ? "That volume pattern didn't match." : "Too many attempts. Try again shortly.");
                    return;
                }
                prefs.edit().remove("failedAttempts").remove("lockedUntil").apply();
            } else if (attempt.length() < 8 || !attempt.contains("U") || !attempt.contains("D")) {
                tell("Use 8–16 presses with both volume buttons.");
                return;
            } else if (firstPattern == null) {
                firstPattern = attempt;
                showLock();
                return;
            } else if (!firstPattern.equals(attempt)) {
                firstPattern = null;
                showLock();
                tell("The two patterns differed. Set it again.");
                return;
            } else {
                Secrets.setPattern(this, attempt);
                firstPattern = null;
            }
            unlocked = true;
            showGallery();
            Runnable pending = afterUnlock;
            afterUnlock = null;
            if (pending != null) pending.run();
        } catch (Exception error) {
            tell("The volume lock couldn't be saved or verified.");
        }
    }

    private void showGallery() {
        if (!unlocked) return;
        base("gallery");
        LinearLayout toolbar = row(page, 0);
        TextView brand = label("SAMIYA", 13, Typeface.BOLD, PEACH);
        brand.setLetterSpacing(.25f);
        toolbar.addView(brand, new LinearLayout.LayoutParams(0, dp(48), 1));
        toolbar.addView(action("Settings", this::showSettings));
        toolbar.addView(action("Lock", this::lock));
        section("Library", 43, Typeface.BOLD, INK, 10);

        List<Vault.Media> library = Vault.list(this);
        long videos = library.stream().filter(Vault.Media::video).count();
        section((library.size() - videos) + " photos  ·  " + videos + " videos",
                15, Typeface.NORMAL, MUTED, 0);
        LinearLayout filters = row(page, 16);
        for (String option : List.of("All", "Photos", "Videos")) {
            Button button = action(option, () -> { filter = option; showGallery(); });
            if (filter.equals(option)) {
                button.setBackground(ripple(0xff733c49, 0xffb77378, 18));
            }
            filters.addView(button);
        }

        List<Vault.Media> visible = library.stream().filter(media -> filter.equals("All")
                || media.video() == filter.equals("Videos")).collect(java.util.stream.Collectors.toList());
        if (visible.isEmpty()) {
            LinearLayout empty = new LinearLayout(this);
            empty.setOrientation(LinearLayout.VERTICAL);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(16), dp(12), dp(16), dp(12));
            empty.setBackground(panel(GLASS, 0x55e8b6b0, 30));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, 0, 1);
            params.topMargin = dp(18);
            page.addView(empty, params);
            ImageView logo = logo(20);
            empty.addView(logo, new LinearLayout.LayoutParams(dp(68), dp(68)));
            TextView title = label(library.isEmpty() ? "Your gallery is empty" : "Nothing in this view",
                    23, Typeface.BOLD, INK);
            title.setGravity(Gravity.CENTER);
            empty.addView(title, new LinearLayout.LayoutParams(-1, dp(52)));
            TextView body = label(library.isEmpty() ? "Move original photos and videos into Samiya."
                    : "Choose another filter or add media.", 15, Typeface.NORMAL, MUTED);
            body.setGravity(Gravity.CENTER);
            empty.addView(body, new LinearLayout.LayoutParams(-1, -2));
        } else {
            GridView grid = new GridView(this);
            grid.setNumColumns(GridView.AUTO_FIT);
            grid.setColumnWidth(dp(104));
            grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
            grid.setHorizontalSpacing(dp(6));
            grid.setVerticalSpacing(dp(6));
            grid.setAdapter(new MediaGrid(visible));
            grid.setOnItemClickListener((parent, tile, position, id) -> showMedia(visible, position));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, 0, 1);
            params.topMargin = dp(14);
            page.addView(grid, params);
        }
        if (!importMessage.isEmpty()) section(importMessage, 14, Typeface.NORMAL, MUTED, 10);
        Button add = action(busy ? "Working…" : "＋  Move photos & videos", this::pickMedia);
        add.setEnabled(!busy);
        add.setBackground(ripple(0xffedab9e, 0xffffd4be, 20));
        add.setTextColor(0xff391823);
        LinearLayout.LayoutParams addParams = new LinearLayout.LayoutParams(-1, dp(54));
        addParams.topMargin = dp(14);
        page.addView(add, addParams);
    }

    private void pickMedia() {
        dialog(new AlertDialog.Builder(this).setTitle("Move original media")
                .setMessage("Samiya verifies each original-byte copy before removing its source. If the file provider blocks removal, Samiya keeps the verified copy and leaves the original in place.")
                .setNegativeButton("Cancel", null).setPositiveButton("Choose files", (box, choice) -> {
                    Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                            .setType("*/*").putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"image/*", "video/*"})
                            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                    startActivityForResult(intent, MEDIA_PICKER);
                }));
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (result != RESULT_OK || data == null) return;
        if (request == MEDIA_PICKER) {
            LinkedHashSet<Uri> selection = new LinkedHashSet<>();
            if (data.getData() != null) selection.add(data.getData());
            if (data.getClipData() != null) {
                for (int i = 0; i < data.getClipData().getItemCount(); i++) {
                    Uri uri = data.getClipData().getItemAt(i).getUri();
                    if (uri != null) selection.add(uri);
                }
            }
            if (!selection.isEmpty()) whenUnlocked(() -> importMedia(selection));
        } else if (request == FOLDER_PICKER && data.getData() != null) {
            Uri tree = data.getData();
            whenUnlocked(() -> {
                try {
                    if (!Backup.isBackupFolder(tree)) {
                        showSettings();
                        tell("Create or select Backup at the top level of Internal storage.");
                        return;
                    }
                    final int readWrite = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
                    if ((data.getFlags() & readWrite) != readWrite) {
                        throw new SecurityException("The Backup folder requires read and write access.");
                    }
                    getContentResolver().takePersistableUriPermission(tree, readWrite);
                    askPassword(tree);
                } catch (Exception error) {
                    tell("Samiya couldn't get write access to that folder.");
                }
            });
        }
    }

    private void whenUnlocked(Runnable work) {
        if (unlocked) work.run();
        else afterUnlock = work;
    }

    private void importMedia(LinkedHashSet<Uri> selection) {
        if (busy) return;
        busy = true;
        importMessage = "";
        showGallery();
        STORAGE.execute(() -> {
            int moved = 0;
            int copied = 0;
            int failed = 0;
            for (Uri uri : selection) {
                try {
                    if (Vault.move(this, uri)) moved++;
                    else copied++;
                } catch (Exception error) {
                    failed++;
                }
            }
            String summary = moved + " moved" + (copied > 0 ? " · " + copied + " copied, originals kept" : "")
                    + (failed > 0 ? " · " + failed + " failed" : "");
            runOnUiThread(() -> {
                busy = false;
                importMessage = summary;
                if (foreground && unlocked && "gallery".equals(screen)) showGallery();
            });
        });
    }

    private void showMedia(List<Vault.Media> visible, int position) {
        base("viewer");
        Vault.Media media = visible.get(position);
        LinearLayout top = row(page, 0);
        top.addView(action("‹ Library", this::showGallery));
        TextView filename = label(media.file().getName(), 15, Typeface.BOLD, INK);
        filename.setSingleLine(true);
        filename.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        filename.setPadding(dp(8), 0, 0, 0);
        top.addView(filename, new LinearLayout.LayoutParams(0, dp(48), 1));

        FrameLayout canvas = new FrameLayout(this);
        canvas.setBackground(panel(0xff120e14, 0x50d6a29f, 24));
        canvas.setClipToOutline(true);
        LinearLayout.LayoutParams canvasParams = new LinearLayout.LayoutParams(-1, 0, 1);
        canvasParams.topMargin = dp(10);
        page.addView(canvas, canvasParams);
        if (media.video()) {
            showVideo(media.file(), canvas);
        } else {
            ImageView image = new ImageView(this);
            image.setScaleType(ImageView.ScaleType.FIT_CENTER);
            image.setContentDescription(media.file().getName());
            canvas.addView(image, new FrameLayout.LayoutParams(-1, -1));
            int edge = Math.min(2600, Math.max(getResources().getDisplayMetrics().widthPixels,
                    getResources().getDisplayMetrics().heightPixels));
            images.execute(() -> {
                Bitmap bitmap = readImage(media.file(), edge);
                runOnUiThread(() -> {
                    if (!unlocked || !image.isAttachedToWindow()) return;
                    if (bitmap != null) image.setImageBitmap(bitmap);
                    else canvas.addView(label("This photo format couldn't be opened.", 15, Typeface.NORMAL, MUTED),
                            new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
                });
            });
        }
        LinearLayout nav = row(page, 9);
        Button previous = action("‹ Previous", () -> showMedia(visible, position - 1));
        previous.setEnabled(position > 0);
        nav.addView(previous);
        TextView index = label((position + 1) + " / " + visible.size(), 14, Typeface.NORMAL, MUTED);
        index.setGravity(Gravity.CENTER);
        nav.addView(index, new LinearLayout.LayoutParams(0, dp(48), 1));
        Button next = action("Next ›", () -> showMedia(visible, position + 1));
        next.setEnabled(position < visible.size() - 1);
        nav.addView(next);
    }

    private void showVideo(File file, FrameLayout canvas) {
        VideoView video = new VideoView(this);
        player = video;
        canvas.addView(video, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        SeekBar progress = new SeekBar(this);
        page.addView(progress, new LinearLayout.LayoutParams(-1, dp(48)));
        LinearLayout controls = row(page, 0);
        Button play = action("Play", () -> {
            if (video.isPlaying()) video.pause();
            else video.start();
        });
        Button back = action("−10 s", () -> video.seekTo(Math.max(0, video.getCurrentPosition() - 10_000)));
        Button forward = action("+10 s", () -> video.seekTo(Math.min(video.getDuration(), video.getCurrentPosition() + 10_000)));
        controls.addView(back);
        controls.addView(play);
        controls.addView(forward);
        TextView time = label("0:00", 14, Typeface.NORMAL, MUTED);
        time.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        controls.addView(time, new LinearLayout.LayoutParams(0, dp(48), 1));
        progress.setEnabled(false);
        play.setEnabled(false);
        back.setEnabled(false);
        forward.setEnabled(false);
        video.setOnErrorListener((engine, code, extra) -> {
            play.setEnabled(false);
            progress.setEnabled(false);
            back.setEnabled(false);
            forward.setEnabled(false);
            tell("Android couldn't play this video format.");
            return true;
        });
        video.setOnPreparedListener(engine -> {
            if (player != video || !unlocked) return;
            progress.setMax(video.getDuration());
            progress.setEnabled(true);
            play.setEnabled(true);
            back.setEnabled(true);
            forward.setEnabled(true);
            video.start();
        });
        video.setOnCompletionListener(engine -> play.setText("Play"));
        progress.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int value, boolean user) {
                if (user) video.seekTo(value);
            }
            @Override public void onStartTrackingTouch(SeekBar bar) {}
            @Override public void onStopTrackingTouch(SeekBar bar) {}
        });
        video.setVideoPath(file.getAbsolutePath());
        handler.post(new Runnable() {
            @Override public void run() {
                if (player != video || !unlocked) return;
                int position = video.getCurrentPosition();
                if (!progress.isPressed()) progress.setProgress(position);
                play.setText(video.isPlaying() ? "Pause" : "Play");
                time.setText(duration(position) + " / " + duration(video.getDuration()));
                handler.postDelayed(this, 300);
            }
        });
    }

    private String duration(int milliseconds) {
        int seconds = Math.max(milliseconds, 0) / 1000;
        return String.format(Locale.getDefault(), "%d:%02d", seconds / 60, seconds % 60);
    }

    private static Bitmap readImage(File file, int edge) {
        try {
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(file), (decoder, info, source) -> {
                Size size = info.getSize();
                double scale = Math.min(1.0, (double) edge / Math.max(size.getWidth(), size.getHeight()));
                decoder.setTargetSize(Math.max(1, (int) (size.getWidth() * scale)),
                        Math.max(1, (int) (size.getHeight() * scale)));
                decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            });
        } catch (Exception unsupported) {
            return null;
        }
    }

    private final class MediaGrid extends BaseAdapter {
        private final List<Vault.Media> visible;
        MediaGrid(List<Vault.Media> visible) { this.visible = new ArrayList<>(visible); }
        @Override public int getCount() { return visible.size(); }
        @Override public Object getItem(int position) { return visible.get(position); }
        @Override public long getItemId(int position) { return position; }

        @Override public View getView(int position, View recycled, ViewGroup parent) {
            FrameLayout tile;
            if (recycled == null) {
                tile = new FrameLayout(GalleryActivity.this);
                tile.setLayoutParams(new android.widget.AbsListView.LayoutParams(-1, dp(115)));
                tile.setBackground(panel(0xff432632, 0x55dfaca9, 16));
                tile.setClipToOutline(true);
                ImageView image = new ImageView(GalleryActivity.this);
                image.setScaleType(ImageView.ScaleType.CENTER_CROP);
                tile.addView(image, new FrameLayout.LayoutParams(-1, -1));
                TextView badge = label("▶", 14, Typeface.BOLD, INK);
                badge.setGravity(Gravity.CENTER);
                badge.setBackground(panel(0xcc221722, 0x55dfaca9, 12));
                FrameLayout.LayoutParams badgeParams = new FrameLayout.LayoutParams(dp(34), dp(26), Gravity.END | Gravity.BOTTOM);
                badgeParams.setMargins(0, 0, dp(6), dp(6));
                tile.addView(badge, badgeParams);
            } else {
                tile = (FrameLayout) recycled;
            }
            Vault.Media media = visible.get(position);
            tile.setContentDescription((media.video() ? "Video, " : "Photo, ") + media.file().getName());
            ImageView image = (ImageView) tile.getChildAt(0);
            tile.getChildAt(1).setVisibility(media.video() ? View.VISIBLE : View.GONE);
            image.setTag(media.hash());
            Bitmap cached = thumbs.get(media.hash());
            image.setImageBitmap(cached);
            if (cached == null) {
                images.execute(() -> {
                    if (!unlocked) return;
                    Bitmap thumb;
                    try {
                        thumb = media.video() ? android.media.ThumbnailUtils.createVideoThumbnail(
                                media.file(), new Size(320, 320), null) : readImage(media.file(), 320);
                    } catch (Exception error) {
                        thumb = null;
                    }
                    if (thumb == null) return;
                    Bitmap ready = thumb;
                    runOnUiThread(() -> {
                        if (!unlocked) return;
                        thumbs.put(media.hash(), ready);
                        if (media.hash().equals(image.getTag())) image.setImageBitmap(ready);
                    });
                });
            }
            return tile;
        }
    }

    private void showSettings() {
        if (!unlocked) return;
        base("settings");
        scrollPage();
        row(page, 0).addView(action("‹ Library", this::showGallery));
        section("Settings", 37, Typeface.BOLD, INK, 12);
        section("Daily backup", 23, Typeface.BOLD, PEACH, 24);
        section("Internal storage / Backup / backup.zip", 15, Typeface.NORMAL, INK, 4);
        section("AES-256 encrypted ZIP. The daily backup keeps earlier media and adds each distinct file once.",
                15, Typeface.NORMAL, MUTED, 8);
        var prefs = Secrets.prefs(this);
        boolean configured = prefs.contains("tree");
        long last = prefs.getLong("lastBackup", 0);
        String error = prefs.getString("backupError", null);
        String status = !configured ? "Setup required" : last == 0 ? "Scheduled" :
                "Last successful backup · " + DateFormat.getMediumDateFormat(this).format(new Date(last))
                        + " " + DateFormat.getTimeFormat(this).format(new Date(last));
        section(status, 14, Typeface.BOLD, INK, 12);
        if (error != null) section(error, 14, Typeface.NORMAL, PEACH, 6);
        LinearLayout backup = row(page, 8);
        Button setup = action(configured ? "Backup setup" : "Set up backup", this::pickBackupFolder);
        setup.setEnabled(!busy);
        backup.addView(setup);
        if (configured) {
            Button run = action(busy ? "Working…" : "Back up now", () -> runBackup(null, null));
            run.setEnabled(!busy);
            backup.addView(run);
        }

        section("Device protection", 23, Typeface.BOLD, PEACH, 24);
        DevicePolicyManager policy = getSystemService(DevicePolicyManager.class);
        ComponentName admin = new ComponentName(this, OwnerReceiver.class);
        boolean owned = policy.isDeviceOwnerApp(getPackageName());
        boolean clearDataBlocked = owned && policy.getUserControlDisabledPackages(admin).contains(getPackageName());
        boolean uninstallBlocked = owned && policy.isUninstallBlocked(admin, getPackageName());
        section((uninstallBlocked ? "Uninstall blocked" : "Uninstall allowed") + " · "
                + (clearDataBlocked ? "Clear data blocked" : "Clear data allowed"), 14, Typeface.BOLD, INK, 8);
        section(owned ? "These controls apply to Samiya on this managed device."
                : "Both protections require Samiya to be provisioned as the Android device owner.",
                15, Typeface.NORMAL, MUTED, 6);
        if (owned) {
            boolean enable = !clearDataBlocked || !uninstallBlocked;
            row(page, 8).addView(action(enable ? "Enable both protections" : "Disable both protections", () -> {
                try {
                    var protectedApps = new ArrayList<>(policy.getUserControlDisabledPackages(admin));
                    protectedApps.remove(getPackageName());
                    if (enable) protectedApps.add(getPackageName());
                    policy.setUserControlDisabledPackages(admin, protectedApps);
                    policy.setUninstallBlocked(admin, getPackageName(), enable);
                    showSettings();
                } catch (SecurityException failure) {
                    showSettings();
                    tell("Android could not apply both policies.");
                }
            }));
        }
    }

    private void pickBackupFolder() {
        Uri initial = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Backup");
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).putExtra(DocumentsContract.EXTRA_INITIAL_URI, initial)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                        | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
        startActivityForResult(intent, FOLDER_PICKER);
    }

    private void askPassword(Uri tree) {
        showSettings();
        EditText password = new EditText(this);
        password.setSingleLine(true);
        password.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        password.setFilters(new InputFilter[]{new InputFilter.LengthFilter(128)});
        password.setHint("ZIP password");
        password.setSaveEnabled(false);
        FrameLayout container = new FrameLayout(this);
        container.setPadding(dp(24), 0, dp(24), 0);
        container.addView(password, new FrameLayout.LayoutParams(-1, -2));
        AlertDialog prompt = dialog(new AlertDialog.Builder(this).setTitle("Backup password")
                .setMessage("Use at least 12 characters. If backup.zip already exists, use its current password.")
                .setView(container).setNegativeButton("Cancel", null).setPositiveButton("Save", null));
        prompt.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String value = password.getText().toString();
            if (value.length() < 12) {
                password.setError("Use at least 12 characters.");
                return;
            }
            password.getText().clear();
            prompt.dismiss();
            runBackup(tree, value);
        });
    }

    private void runBackup(Uri folder, String password) {
        if (busy) return;
        busy = true;
        showSettings();
        STORAGE.execute(() -> {
            try {
                if (folder == null) Backup.run(this);
                else Backup.configure(this, folder, password);
                BackupJob.record(this, "lastBackup", null);
            } catch (Exception error) {
                BackupJob.record(this, null, error);
            }
            runOnUiThread(() -> {
                busy = false;
                if (foreground && unlocked && "settings".equals(screen)) showSettings();
            });
        });
    }

    @Override public void onBackPressed() {
        if ("settings".equals(screen) || "viewer".equals(screen)) showGallery();
        else if (unlocked) lock();
        else super.onBackPressed();
    }

    private void base(String name) {
        if (player != null) {
            player.stopPlayback();
            player = null;
        }
        screen = name;
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(18), dp(10), dp(18), dp(14));
        page.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xff45242e, 0xff271820, 0xff19131c}));
        setContentView(page);
    }

    private void scrollPage() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(body);
        page.addView(scroll, new LinearLayout.LayoutParams(-1, -1));
        page = body;
    }

    private TextView section(String text, int size, int style, int color, int margin) {
        TextView view = label(text, size, style, color);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(margin);
        page.addView(view, params);
        return view;
    }

    private TextView label(String text, int size, int style, int color) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(size);
        view.setTypeface(Typeface.create("sans-serif", style));
        view.setTextColor(color);
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }

    private LinearLayout row(LinearLayout parent, int margin) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(margin);
        parent.addView(row, params);
        return row;
    }

    private Button action(String text, Runnable work) {
        Button button = new Button(this);
        button.setAllCaps(false);
        button.setText(text);
        button.setTextSize(14);
        button.setTextColor(new ColorStateList(new int[][]{
                new int[]{-android.R.attr.state_enabled}, new int[]{}}, new int[]{0xff9c858b, INK}));
        button.setMinHeight(dp(48));
        button.setMinimumHeight(dp(48));
        button.setMinimumWidth(dp(48));
        button.setPadding(dp(12), 0, dp(12), 0);
        button.setBackground(ripple(GLASS, 0x55e8b6b0, 18));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, -2);
        params.rightMargin = dp(6);
        button.setLayoutParams(params);
        button.setOnClickListener(view -> work.run());
        return button;
    }

    private ImageView logo(int radius) {
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.samiya);
        logo.setScaleType(ImageView.ScaleType.CENTER_CROP);
        logo.setBackground(panel(0xff45242e, 0xffb77378, radius));
        logo.setClipToOutline(true);
        return logo;
    }

    private GradientDrawable panel(int fill, int stroke, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(fill);
        shape.setCornerRadius(dp(radius));
        shape.setStroke(dp(1), stroke);
        return shape;
    }

    private android.graphics.drawable.RippleDrawable ripple(int fill, int stroke, int radius) {
        return new android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(0x35ffffff),
                panel(fill, stroke, radius), panel(Color.WHITE, Color.WHITE, radius));
    }

    private AlertDialog dialog(AlertDialog.Builder builder) {
        activeDialog = builder.create();
        activeDialog.show();
        return activeDialog;
    }

    private void tell(String message) {
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_LONG).show();
    }

    private int dp(float size) {
        return Math.round(size * getResources().getDisplayMetrics().density);
    }
}
