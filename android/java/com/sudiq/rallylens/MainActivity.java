package com.sudiq.rallylens;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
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

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.WHITE);

        FrameLayout previewHolder = new FrameLayout(this);
        previewHolder.setBackgroundColor(Color.BLACK);
        previewView = new TextureView(this);
        previewHolder.addView(previewView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        previewView.setVisibility(View.GONE);
        root.addView(previewHolder, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(220)));

        statusView = new TextView(this);
        statusView.setPadding(dp(16), dp(12), dp(16), dp(8));
        statusView.setTextSize(15f);
        statusView.setTextColor(Color.rgb(30, 30, 30));
        root.addView(statusView);

        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setVisibility(View.GONE);
        root.addView(progressBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(6)));

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setPadding(dp(12), dp(10), dp(12), dp(6));

        recordButton = new Button(this);
        recordButton.setText("Record");
        recordButton.setOnClickListener(v -> onRecordClicked());
        buttons.addView(recordButton, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        importButton = new Button(this);
        importButton.setText("Pick a video");
        importButton.setOnClickListener(v -> pickVideo());
        buttons.addView(importButton, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        saveAllButton = new Button(this);
        saveAllButton.setText("Save clips");
        saveAllButton.setEnabled(false);
        saveAllButton.setOnClickListener(v -> saveAllToGallery());
        buttons.addView(saveAllButton, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        root.addView(buttons);

        ScrollView scroll = new ScrollView(this);
        clipList = new LinearLayout(this);
        clipList.setOrientation(LinearLayout.VERTICAL);
        clipList.setPadding(dp(8), dp(4), dp(8), dp(24));
        scroll.addView(clipList);
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        return root;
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
        previewView.setVisibility(View.VISIBLE);
        statusView.setText("Opening the camera…");
        recorder = new Camera2Recorder(this, previewView, new Camera2Recorder.Listener() {
            @Override
            public void onRecordingStarted() {
                recordButton.setText("Stop");
                statusView.setText("Recording. Prop the phone at the side of the court, whole court in frame.");
            }

            @Override
            public void onError(String message) {
                previewView.setVisibility(View.GONE);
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
        previewView.setVisibility(View.GONE);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        recordButton.setText("Record");
        if (currentRecording == null || !currentRecording.exists() || currentRecording.length() == 0) {
            statusView.setText("Nothing was recorded.");
            return;
        }
        statusView.setText("Saved " + currentRecording.getName() + ". Finding the rallies…");
        process(currentRecording);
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
                ui.post(() -> process(copied));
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

        int minutes = (int) (durationS / 60);
        String summary = String.format(Locale.UK,
                "%d rallies from %d strikes in %dm %02ds. Tap a rally to watch it.",
                made.size(), strikeCount, minutes, (int) (durationS % 60));
        statusView.setText(summary);
        saveAllButton.setEnabled(!made.isEmpty());

        clipList.removeAllViews();
        for (int i = 0; i < made.size(); i++) {
            final File clip = made.get(i);
            final StrikeDetector.Rally rally = rallies.get(i);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(dp(8), dp(10), dp(8), dp(10));

            TextView label = new TextView(this);
            label.setText(String.format(Locale.UK, "Rally %d  ·  %s–%s  ·  %d hits",
                    i + 1, clock(rally.startS), clock(rally.endS), rally.strikes));
            label.setTextSize(15f);
            label.setTextColor(Color.rgb(20, 20, 20));
            row.addView(label, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            Button play = new Button(this);
            play.setText("Play");
            play.setOnClickListener(v -> playClip(clip));
            row.addView(play);

            clipList.addView(row);
        }
        if (made.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("No rallies found. Recording needs the ball strikes to be audible: "
                    + "put the phone near the court, and check it was not muted.");
            empty.setPadding(dp(8), dp(16), dp(8), dp(8));
            clipList.addView(empty);
        }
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
        saveAllButton.setEnabled(false);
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
