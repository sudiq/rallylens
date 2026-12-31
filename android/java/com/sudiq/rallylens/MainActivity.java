package com.sudiq.rallylens;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.StatFs;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.view.Gravity;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.MediaController;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * One screen: record a match (or pick an existing video), then get the rallies
 * back as separate clips. All on the phone; nothing is uploaded anywhere.
 */
public class MainActivity extends Activity {

    private static final int REQ_PERMISSIONS = 1001;
    private static final int REQ_PICK_VIDEO = 1002;

    private TextureView previewView;
    private TextView statusView;
    private ProgressBar progressBar;
    private LinearLayout clipList;
    private Button recordButton;
    private Button importButton;
    private Button saveAllButton;
    private TextView summaryView;
    private View previewHolder;

    private Camera2Recorder recorder;
    private File currentRecording;
    private File workDir;

    private final List<File> clips = new ArrayList<>();
    private final List<StrikeDetector.Rally> rallies = new ArrayList<>();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private volatile boolean busy;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        workDir = new File(getExternalFilesDir(null), "rallylens");
        //noinspection ResultOfMethodCallIgnored
        workDir.mkdirs();
        setContentView(buildUi());
        statusView.setText("Record a match, or pick a video you already have. "
                + "The app listens for ball strikes and cuts each rally out.");
    }

    // Palette: dark court at night, one accent for the thing to press.
    private static final int BG = 0xFF0E1116;
    private static final int CARD = 0xFF171C23;
    private static final int TEXT = 0xFFF2F5F7;
    private static final int MUTED = 0xFF8A94A0;
    private static final int ACCENT = 0xFFC6FF00;

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(dp(20), dp(18), dp(20), dp(12));

        TextView title = new TextView(this);
        title.setText("RallyLens");
        title.setTextSize(30f);
        title.setTypeface(title.getTypeface(), android.graphics.Typeface.BOLD);
        title.setTextColor(ACCENT);
        root.addView(title);

        TextView subtitle = new TextView(this);
        subtitle.setText("Record a match, or pick one you already have. "
                + "The rallies are cut out on the phone.");
        subtitle.setTextSize(13f);
        subtitle.setTextColor(MUTED);
        subtitle.setPadding(0, dp(4), 0, dp(14));
        root.addView(subtitle);

        FrameLayout holder = new FrameLayout(this);
        holder.setBackgroundColor(Color.BLACK);
        previewView = new TextureView(this);
        holder.addView(previewView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        holder.setVisibility(View.GONE);
        previewHolder = holder;
        root.addView(holder, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(200)));

        recordButton = new Button(this);
        recordButton.setText("Record");
        recordButton.setTextSize(18f);
        recordButton.setTextColor(Color.BLACK);
        recordButton.setAllCaps(false);
        recordButton.setBackground(rounded(ACCENT, 14));
        recordButton.setOnClickListener(v -> onRecordClicked());
        LinearLayout.LayoutParams recordParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(58));
        recordParams.topMargin = dp(4);
        root.addView(recordButton, recordParams);

        importButton = new Button(this);
        importButton.setText("Pick a video");
        importButton.setTextSize(16f);
        importButton.setTextColor(TEXT);
        importButton.setAllCaps(false);
        importButton.setBackground(rounded(CARD, 14));
        importButton.setOnClickListener(v -> pickVideo());
        LinearLayout.LayoutParams importParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(50));
        importParams.topMargin = dp(10);
        root.addView(importButton, importParams);

        statusView = new TextView(this);
        statusView.setPadding(0, dp(16), 0, dp(6));
        statusView.setTextSize(14f);
        statusView.setTextColor(MUTED);
        root.addView(statusView);

        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setVisibility(View.GONE);
        root.addView(progressBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(6)));

        LinearLayout summaryRow = new LinearLayout(this);
        summaryRow.setOrientation(LinearLayout.HORIZONTAL);
        summaryRow.setPadding(0, dp(14), 0, dp(6));

        summaryView = new TextView(this);
        summaryView.setTextSize(15f);
        summaryView.setTextColor(TEXT);
        summaryView.setTypeface(summaryView.getTypeface(), android.graphics.Typeface.BOLD);
        summaryView.setSingleLine(true);
        summaryView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        summaryRow.addView(summaryView, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        saveAllButton = new Button(this);
        saveAllButton.setText("Save all");
        saveAllButton.setTextSize(13f);
        saveAllButton.setAllCaps(false);
        saveAllButton.setTextColor(ACCENT);
        saveAllButton.setBackgroundColor(Color.TRANSPARENT);
        saveAllButton.setVisibility(View.GONE);
        saveAllButton.setOnClickListener(v -> saveAllToGallery());
        summaryRow.addView(saveAllButton);

        root.addView(summaryRow);

        ScrollView scroll = new ScrollView(this);
        clipList = new LinearLayout(this);
        clipList.setOrientation(LinearLayout.VERTICAL);
        clipList.setPadding(0, 0, 0, dp(24));
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(clipList);
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        return root;
    }

    private GradientDrawable rounded(int colour, int radiusDp) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(colour);
        shape.setCornerRadius(dp(radiusDp));
        return shape;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    // ---------------------------------------------------------------- record

    private void onRecordClicked() {
        if (busy) {
            toast("Still working on the last one");
            return;
        }
        if (recorder != null && recorder.isRecording()) {
            stopRecording();
            return;
        }
        if (!hasPermissions()) {
            requestPermissions(new String[]{Manifest.permission.CAMERA,
                    Manifest.permission.RECORD_AUDIO}, REQ_PERMISSIONS);
            return;
        }
        startRecording();
    }

    private boolean hasPermissions() {
        return checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
                && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_PERMISSIONS) {
            if (hasPermissions()) {
                startRecording();
            } else {
                statusView.setText("Camera and microphone access are needed to record a match.");
                new AlertDialog.Builder(this)
                        .setTitle("Camera and microphone needed")
                        .setMessage("RallyLens records in the app, so it needs both. "
                                + "You can grant them in the phone's settings and come back.")
                        .setPositiveButton("Open settings", (d, w) -> {
                            Intent settings = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    Uri.fromParts("package", getPackageName(), null));
                            startActivity(settings);
                        })
                        .setNegativeButton("Not now", null)
                        .show();
            }
        }
    }

    private void startRecording() {
        //noinspection ResultOfMethodCallIgnored
        workDir.mkdirs();
        long free = freeBytes();
        if (free < MIN_FREE_BYTES) {
            statusView.setText("Not enough free space to record: "
                    + megabytes(free) + " MB free, need at least 500 MB.");
            return;
        }
        if (free < COMFORTABLE_FREE_BYTES) {
            long minutes = (long) (free / BYTES_PER_SECOND / 60);
            toast("Only " + (free / (1024L * 1024 * 1024)) + " GB free: about "
                    + minutes + " minutes of 1080p");
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        currentRecording = new File(workDir, "match-" + stamp() + ".mp4");
        previewHolder.setVisibility(View.VISIBLE);
        statusView.setText("Opening the camera…");
        recorder = new Camera2Recorder(this, previewView, new Camera2Recorder.Listener() {
            @Override
            public void onRecordingStarted() {
                recordButton.setText("Stop");
                statusView.setText("Recording. Prop the phone at the side of the court, whole court in frame.");
            }

            @Override
            public void onError(String message) {
                previewHolder.setVisibility(View.GONE);
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                recordButton.setText("Record");
                recorder = null;
                statusView.setText(message);
                if (currentRecording != null && currentRecording.exists() && currentRecording.length() > 0) {
                    process(currentRecording);
                }
            }
        });
        recorder.start(currentRecording);
    }

    private void stopRecording() {
        if (recorder != null) {
            recorder.stop();
            recorder = null;
        }
        previewHolder.setVisibility(View.GONE);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        recordButton.setText("Record");
        if (currentRecording == null || !currentRecording.exists() || currentRecording.length() == 0) {
            statusView.setText("Nothing was recorded.");
            return;
        }
        statusView.setText("Saved " + currentRecording.getName() + ". Mark the rallies…");
        openEditor(currentRecording);
    }

    // ------------------------------------------------------------------ pick

    private void pickVideo() {
        if (busy) {
            toast("Still working on the last one");
            return;
        }
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("video/*");
        startActivityForResult(intent, REQ_PICK_VIDEO);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_VIDEO && resultCode == RESULT_OK && data != null && data.getData() != null) {
            final Uri uri = data.getData();
            final String name = queryName(uri);
            final long size = querySize(uri);
            long free = freeBytes();
            if (size > 0 && free < size + MIN_FREE_BYTES) {
                statusView.setText("That video is " + megabytes(size) + " MB and there is only "
                        + megabytes(free) + " MB free. Free some space first.");
                return;
            }
            busy = true;
            progressBar.setVisibility(View.VISIBLE);
            statusView.setText("Copying " + name + "…");
            new Thread(() -> {
                File copied = new File(workDir, "import-" + stamp() + ".mp4");
                try (InputStream in = getContentResolver().openInputStream(uri);
                     OutputStream out = new FileOutputStream(copied)) {
                    if (in == null) {
                        throw new IOException("Could not open that file");
                    }
                    byte[] buf = new byte[1 << 16];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                    }
                } catch (IOException e) {
                    ui.post(() -> {
                        busy = false;
                        progressBar.setVisibility(View.GONE);
                        statusView.setText("Could not copy that video: " + e.getMessage());
                    });
                    return;
                }
                ui.post(() -> openEditor(copied));
            }).start();
        }
    }

    private long querySize(Uri uri) {
        try (android.database.Cursor c = getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.SIZE);
                if (idx >= 0 && !c.isNull(idx)) {
                    return c.getLong(idx);
                }
            }
        } catch (RuntimeException ignored) {
        }
        return -1;
    }

    private String queryName(Uri uri) {
        try (android.database.Cursor c = getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) {
                    String value = c.getString(idx);
                    if (value != null) {
                        return value;
                    }
                }
            }
        } catch (RuntimeException ignored) {
        }
        return "video";
    }

    private void openEditor(File source) {
        busy = false;
        progressBar.setVisibility(View.GONE);
        Intent intent = new Intent(this, EditorActivity.class);
        intent.putExtra(EditorActivity.EXTRA_SOURCE, source.getAbsolutePath());
        startActivity(intent);
    }

    // -------------------------------------------------------------- analysis

    private void process(final File source) {
        busy = true;
        progressBar.setVisibility(View.VISIBLE);
        progressBar.setProgress(0);
        clearResults();
        statusView.setText("Listening to the audio…");
        new Thread(() -> {
            try {
                final StrikeDetector.Config cfg = new StrikeDetector.Config();
                AudioAnalyzer.Result result = AudioAnalyzer.analyze(source, cfg, (fraction, label) -> {
                    final int pct = Math.max(1, Math.min(40, (int) (fraction * 40)));
                    ui.post(() -> {
                        progressBar.setProgress(pct);
                        statusView.setText(label + "…");
                    });
                });
                if (!result.hasAudio || result.envDb.length == 0) {
                    ui.post(() -> finishWith("That video has no audio track, so there are no strikes to find."));
                    return;
                }
                final double durationS = result.durationUs > 0
                        ? result.durationUs / 1_000_000.0 : result.envDb.length * cfg.frameMs / 1000.0;
                final int[] strikes = StrikeDetector.findStrikes(result.envDb, cfg);
                final List<StrikeDetector.Rally> found =
                        StrikeDetector.groupRallies(strikes, cfg.frameMs, durationS, cfg);

                final List<File> made = new ArrayList<>();
                final List<StrikeDetector.Rally> kept = new ArrayList<>();
                for (int i = 0; i < found.size(); i++) {
                    final StrikeDetector.Rally rally = found.get(i);
                    final int index = i + 1;
                    File dest = new File(workDir, String.format(Locale.UK, "rally-%02d.mp4", index));
                    try {
                        ClipCutter.cut(source, rally.startS, rally.endS, dest);
                        made.add(dest);
                        kept.add(rally);
                    } catch (IOException e) {
                        // a clip that will not cut is skipped rather than failing the run
                    }
                    final int pct = 40 + (int) (55.0 * (i + 1) / Math.max(1, found.size()));
                    ui.post(() -> {
                        progressBar.setProgress(pct);
                        statusView.setText("Cutting rally " + index + " of " + found.size());
                    });
                }
                final int strikeCount = strikes.length;
                ui.post(() -> showResults(source, kept, made, strikeCount, durationS));
            } catch (Exception e) {
                final String message = e.getMessage() == null ? e.toString() : e.getMessage();
                ui.post(() -> finishWith("Could not process that video: " + message));
            }
        }).start();
    }

    private void showResults(File source, List<StrikeDetector.Rally> found,
                             List<File> made, int strikeCount, double durationS) {
        busy = false;
        progressBar.setVisibility(View.GONE);
        clips.clear();
        clips.addAll(made);
        rallies.clear();
        rallies.addAll(found);

        int longestHits = 0;
        double longestS = 0;
        for (StrikeDetector.Rally r : found) {
            longestHits = Math.max(longestHits, r.strikes);
            longestS = Math.max(longestS, r.lengthS());
        }
        summaryView.setText(made.isEmpty()
                ? "No rallies found"
                : made.size() + (made.size() == 1 ? " rally" : " rallies")
                        + "  ·  " + strikeCount + " hits");
        saveAllButton.setVisibility(made.isEmpty() ? View.GONE : View.VISIBLE);
        statusView.setText(String.format(Locale.UK,
                "%d min of video  ·  longest rally %d hits  ·  counts include bounces",
                Math.max(1, Math.round(durationS / 60.0)), longestHits));

        clipList.removeAllViews();
        for (int i = 0; i < made.size(); i++) {
            final File clip = made.get(i);
            final StrikeDetector.Rally rally = rallies.get(i);
            clipList.addView(clipCard(i + 1, clip, rally));
        }
        if (made.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("No rallies found. Recording needs the ball strikes to be audible: "
                    + "put the phone near the court, and check it was not muted.");
            empty.setTextColor(MUTED);
            empty.setPadding(dp(4), dp(16), dp(4), dp(8));
            clipList.addView(empty);
        }
    }

    /** One rally: a frame from the clip, the numbers, and a play button. */
    private View clipCard(int number, File clip, StrikeDetector.Rally rally) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setBackground(rounded(CARD, 14));
        card.setPadding(dp(10), dp(10), dp(10), dp(10));
        card.setGravity(Gravity.CENTER_VERTICAL);

        ImageView thumb = new ImageView(this);
        thumb.setBackgroundColor(0xFF0A0D11);
        thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
        LinearLayout.LayoutParams thumbParams = new LinearLayout.LayoutParams(dp(88), dp(50));
        thumbParams.rightMargin = dp(12);
        card.addView(thumb, thumbParams);
        loadThumbnail(clip, thumb);

        LinearLayout text = new LinearLayout(this);
        text.setOrientation(LinearLayout.VERTICAL);
        TextView title = new TextView(this);
        title.setText("Rally " + number);
        title.setTextSize(16f);
        title.setTextColor(TEXT);
        title.setTypeface(title.getTypeface(), android.graphics.Typeface.BOLD);
        text.addView(title);
        TextView detail = new TextView(this);
        detail.setText(String.format(Locale.UK, "%s – %s  ·  %d hits",
                clock(rally.startS), clock(rally.endS), rally.strikes));
        detail.setTextSize(13f);
        detail.setTextColor(MUTED);
        detail.setSingleLine(true);
        detail.setEllipsize(android.text.TextUtils.TruncateAt.END);
        text.addView(detail);
        card.addView(text, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button play = new Button(this);
        play.setText("▶");
        play.setTextSize(20f);
        play.setPadding(dp(8), 0, dp(4), 0);
        play.setMinWidth(0);
        play.setMinimumWidth(0);
        play.setTextColor(ACCENT);
        play.setBackgroundColor(Color.TRANSPARENT);
        play.setOnClickListener(v -> playClip(clip));
        card.addView(play);

        LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardParams.bottomMargin = dp(8);
        card.setLayoutParams(cardParams);
        return card;
    }

    /** A frame from the clip as its thumbnail, decoded off the UI thread. */
    private void loadThumbnail(final File clip, final ImageView view) {
        new Thread(() -> {
            Bitmap frame = null;
            MediaMetadataRetriever retriever = new MediaMetadataRetriever();
            try {
                retriever.setDataSource(clip.getAbsolutePath());
                frame = retriever.getFrameAtTime(500_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
            } catch (RuntimeException ignored) {
                // no frame: the card just shows the placeholder
            } finally {
                try {
                    retriever.release();
                } catch (RuntimeException | java.io.IOException ignored) {
                }
            }
            if (frame != null) {
                final Bitmap bitmap = frame;
                ui.post(() -> view.setImageBitmap(bitmap));
            }
        }).start();
    }

    private void playClip(File clip) {
        VideoView video = new VideoView(this);
        MediaController controller = new MediaController(this);
        video.setMediaController(controller);
        controller.setAnchorView(video);
        video.setVideoPath(clip.getAbsolutePath());
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(clip.getName())
                .setView(video)
                .setPositiveButton("Close", null)
                .create();
        dialog.setOnDismissListener(d -> video.stopPlayback());
        dialog.show();
        video.start();
    }

    private void saveAllToGallery() {
        if (clips.isEmpty()) {
            return;
        }
        final List<File> toSave = new ArrayList<>(clips);
        new Thread(() -> {
            int saved = 0;
            String error = null;
            for (int i = 0; i < toSave.size(); i++) {
                File clip = toSave.get(i);
                String name = String.format(Locale.UK, "RallyLens-%s-%02d.mp4", stamp(), i + 1);
                try {
                    GalleryExport.save(this, clip, name);
                    saved++;
                } catch (IOException | SecurityException e) {
                    error = e.getMessage();
                }
            }
            final int done = saved;
            final String failure = error;
            ui.post(() -> statusView.setText(failure == null
                    ? "Saved " + done + " clips to Movies/RallyLens."
                    : "Saved " + done + " clips; the rest failed: " + failure));
        }).start();
    }

    // ------------------------------------------------------------------ misc

    private void clearResults() {
        clips.clear();
        rallies.clear();
        clipList.removeAllViews();
        summaryView.setText("");
        saveAllButton.setVisibility(View.GONE);
    }

    private void finishWith(String message) {
        busy = false;
        progressBar.setVisibility(View.GONE);
        statusView.setText(message);
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private static final long BYTES_PER_SECOND = 1_250_000L; // 10 Mbps
    private static final long MIN_FREE_BYTES = 500L * 1024 * 1024;
    private static final long COMFORTABLE_FREE_BYTES = 4L * 1024 * 1024 * 1024;

    private long freeBytes() {
        try {
            return new StatFs(workDir.getAbsolutePath()).getAvailableBytes();
        } catch (RuntimeException e) {
            return Long.MAX_VALUE;
        }
    }

    private static long megabytes(long bytes) {
        return bytes / (1024L * 1024);
    }

    private static String clock(double seconds) {
        int total = (int) Math.round(seconds);
        return String.format(Locale.UK, "%d:%02d", total / 60, total % 60);
    }

    private static String stamp() {
        return new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.UK).format(new Date());
    }

    @Override
    protected void onStop() {
        // Screen locked, a call arrived, or he switched apps: stop and keep the
        // recording instead of leaving an unfinished file behind.
        if (recorder != null && recorder.isRecording()) {
            stopRecording();
        }
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        if (recorder != null) {
            recorder.stop();
            recorder = null;
        }
        super.onDestroy();
    }
}
