package com.sudiq.rallylens;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.media.AudioManager;
import android.media.ToneGenerator;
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
import java.util.Arrays;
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
    private Button recordButton;
    private Button importButton;
    private Button saveAllButton;
    private View previewHolder;
    private TextView titleView;
    private TextView subtitleView;
    /** Recordings already on the phone, so a match is not lost when the screen closes. */
    private LinearLayout recentBox;
    private View spacer;
    private View normalLayer;
    private View filmingLayer;
    private TextView filmStatus;
    private Button stopButton;

    private Camera2Recorder recorder;

    /** Off only in the JVM render harness, which has no camera to open. */
    static boolean PREVIEW_ENABLED = true;

    // ---- setup check on the record screen
    private AutoFitTextureView setupPreview;
    private TextView filmElapsed;
    private TextView countdownText;
    private LinearLayout countdownRow;
    private CourtGuides guides;
    private int countdownSeconds = 0;
    private boolean standby;
    private boolean countingDown;
    private long recordStartedAt;
    private final Handler elapsedHandler = new Handler(Looper.getMainLooper());
    private final Runnable elapsedTick = new Runnable() {
        @Override
        public void run() {
            if (!standby && recordStartedAt > 0) {
                long secs = (System.currentTimeMillis() - recordStartedAt) / 1000;
                filmElapsed.setText(String.format(java.util.Locale.UK, "%d:%02d",
                        secs / 60, secs % 60));
                elapsedHandler.postDelayed(this, 500);
            }
        }
    };
    private Camera2Recorder previewRecorder;
    private SetupCheck setupCheck;
    private LinearLayout setupPanel;
    private TextView setupPill;
    private TextView[] setupRows;
    private ToneGenerator chime;
    private final java.util.List<Button> countdownChips = new java.util.ArrayList<>();
    private long lastFrames;
    private long lastSampleAt;
    private boolean setupOpen = true;
    private final Handler setupHandler = new Handler(Looper.getMainLooper());
    private final Runnable setupTick = new Runnable() {
        @Override
        public void run() {
            sampleSetup();
            setupHandler.postDelayed(this, 1000);
        }
    };
    private File currentRecording;
    private File workDir;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private volatile boolean busy;
    private boolean openingCamera;
    /** A close is in flight: one screen transition, however many taps arrive. */
    private boolean closing;

    /** How long the screen gets to finish turning landscape before the camera opens. */
    private static final long LANDSCAPE_SETTLE_MS = 400;

    private final Runnable openCameraTask = this::openCamera;

    @Override
    protected void onResume() {
        super.onResume();
        // The camera opens on the standby record screen only, never here.
        if (standby) {
            startSetupPreview();
        }
        refreshRecents();
    }

    /**
     * A recording that is not on this list cannot be reached from the app:
     * Android keeps app files out of the system picker. That is how a 30 minute
     * match became unreachable once its screen was closed.
     */
        /** Opens the preview for the setup check, and the tick that reads it. */
    private void startSetupPreview() {
        if (!PREVIEW_ENABLED || previewRecorder != null || previewView == null
                || recorder != null || openingCamera) {
            return;
        }
        setupCheck = new SetupCheck();
        lastFrames = 0;
        lastSampleAt = System.currentTimeMillis();
        previewRecorder = new Camera2Recorder(this, previewView, new Camera2Recorder.Listener() {
            @Override
            public void onRecordingStarted() {
            }

            @Override
            public void onError(String message) {
                say("Preview: " + message);
            }
        });
        try {
            previewRecorder.openPreview();
        } catch (RuntimeException e) {
            // No camera to check (a test harness, or the camera is busy): the
            // panel keeps its checking rows rather than taking the screen down.
            say("Setup check could not open the camera: " + e.getMessage());
        }
        setupHandler.removeCallbacks(setupTick);
        setupHandler.post(setupTick);
    }

    /** Gives the camera back the moment the screen is not in front. */
    private void stopSetupPreview() {
        setupHandler.removeCallbacks(setupTick);
        if (previewRecorder != null) {
            previewRecorder.closePreview();
            previewRecorder = null;
        }
    }

    /** Once a second: what the camera is really doing, and what the frame looks like. */
    private void sampleSetup() {
        if (setupCheck == null || previewRecorder == null) {
            return;
        }
        long now = System.currentTimeMillis();
        long frames = previewRecorder.previewFrames();
        double dt = (now - lastSampleAt) / 1000.0;
        if (dt > 0.2) {
            setupCheck.setRate((frames - lastFrames) / dt);
            lastFrames = frames;
            lastSampleAt = now;
        }
        setupCheck.setFormat(previewRecorder.videoWidth(), previewRecorder.videoHeight(),
                previewRecorder.requestedFps(), previewRecorder.bestWidth(),
                previewRecorder.bestHeight(), previewRecorder.bestFps());

        Bitmap frame = null;
        try {
            frame = previewView.getBitmap(160, 90);
        } catch (RuntimeException ignored) {
        }
        if (frame != null) {
            measureFrame(frame);
            frame.recycle();
        }
        renderSetup(now);
    }

    /** Light and court coverage from one small frame. Cheap on purpose. */
    private void measureFrame(Bitmap frame) {
        int w = frame.getWidth();
        int h = frame.getHeight();
        int[] pixels = new int[w * h];
        frame.getPixels(pixels, 0, w, 0, 0, w, h);
        double sum = 0;
        int clipped = 0;
        int court = 0;
        int courtTop = 0;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int c = pixels[y * w + x];
                int r = (c >> 16) & 0xFF;
                int g = (c >> 8) & 0xFF;
                int b = c & 0xFF;
                int luma = (int) (0.299 * r + 0.587 * g + 0.114 * b);
                sum += luma;
                if (luma > 248) {
                    clipped++;
                }
                // Court surfaces are the blue and green of the paint, not the
                // grey of a fence or the sky: blue or green clearly leading.
                boolean painted = (b > r + 12 && b > g - 30) || (g > r + 10 && g > b - 20);
                if (painted && luma > 40 && luma < 230) {
                    court++;
                    if (y < h / 2) {
                        courtTop++;
                    }
                }
            }
        }
        int total = w * h;
        setupCheck.setLight(sum / total, clipped / (double) total);
        setupCheck.setFraming(court / (double) total, courtTop > total * 0.02);
    }

    private void renderSetup(long now) {
        SetupCheck.Row[] rows = {setupCheck.format, setupCheck.rate,
                setupCheck.framing, setupCheck.light};
        for (int i = 0; i < rows.length && i < setupRows.length; i++) {
            SetupCheck.Row row = rows[i];
            String mark = row.state == SetupCheck.State.OK ? "\u2713"
                    : row.state == SetupCheck.State.FIX ? "\u2715" : "\u00b7";
            String text = mark + "  " + row.label + "  \u00b7  " + row.detail;
            if (row.state == SetupCheck.State.FIX && row.fix.length() > 0) {
                text = text + "\n      " + row.fix;
            }
            setupRows[i].setText(text);
            setupRows[i].setTextColor(row.state == SetupCheck.State.OK ? ACCENT
                    : row.state == SetupCheck.State.FIX ? 0xFFFF8A65 : MUTED);
        }
        if (setupCheck.chimeDue(now)) {
            playChime();
            setupOpen = false;
            setupPanel.setVisibility(View.GONE);
            setupPill.setText("Setup ready  \u00b7  " + setupCheck.format.detail);
            setupPill.setVisibility(View.VISIBLE);
        }
        if (!setupOpen) {
            setupPanel.setVisibility(View.GONE);
        }
        if (guides != null) {
            guides.setOk(setupCheck.framing.state == SetupCheck.State.OK);
        }
    }

    private void playChime() {
        try {
            if (chime == null) {
                chime = new ToneGenerator(AudioManager.STREAM_MUSIC, 80);
            }
            chime.startTone(ToneGenerator.TONE_PROP_BEEP, 120);
            ui.postDelayed(() -> {
                try {
                    chime.startTone(ToneGenerator.TONE_PROP_ACK, 140);
                } catch (RuntimeException ignored) {
                }
            }, 160);
        } catch (RuntimeException ignored) {
            // No tone generator is not worth a crash; the pill still appears.
        }
    }

    /** Fills the panel for a render test: 0 checking, 1 all green, 2 with fixes. */
    void fillSetupForTest(int state) {
        setupCheck = new SetupCheck();
        if (state == 1) {
            setupCheck.setFormat(3840, 2160, 60, 3840, 2160, 60);
            setupCheck.setRate(59);
            setupCheck.setFraming(0.42, true);
            setupCheck.setLight(120, 0.02);
        } else if (state == 2) {
            setupCheck.setFormat(1920, 1080, 30, 3840, 2160, 60);
            setupCheck.setRate(28);
            setupCheck.setFraming(0.12, false);
            setupCheck.setLight(22, 0.0);
        }
        renderSetup(System.currentTimeMillis());
    }

    /** Court alignment lines over the preview: far baseline, near baseline, centre. */
    private static final class CourtGuides extends View {
        private final android.graphics.Paint paint = new android.graphics.Paint();
        private boolean ok;

        CourtGuides(android.content.Context context) {
            super(context);
            paint.setStrokeWidth(3f);
            paint.setColor(0x66FFFFFF);
            paint.setStyle(android.graphics.Paint.Style.STROKE);
        }

        void setOk(boolean ok) {
            this.ok = ok;
            paint.setColor(ok ? 0xCCB6FF00 : 0x66FFFFFF);
            invalidate();
        }

        @Override
        protected void onDraw(android.graphics.Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            // The far baseline should sit about a third down, the near one at
            // the bottom, with the centre line between the sidelines.
            canvas.drawLine(0, h * 0.34f, w, h * 0.34f, paint);
            canvas.drawLine(0, h * 0.88f, w, h * 0.88f, paint);
            canvas.drawLine(w / 2f, h * 0.34f, w / 2f, h * 0.88f, paint);
        }
    }

    private void refreshRecents() {
        if (recentBox == null || workDir == null) {
            return;
        }
        recentBox.removeAllViews();
        File[] files = workDir.listFiles((dir, name) -> name.endsWith(".mp4"));
        if (files == null || files.length == 0) {
            if (subtitleView != null) {
                subtitleView.setText("Record a match, or pick one you already have. "
                        + "The rallies are cut out on the phone.");
            }
            return;
        }
        Arrays.sort(files, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        if (subtitleView != null) {
            subtitleView.setText(files.length + (files.length == 1
                    ? " recording on this phone" : " recordings on this phone"));
        }
        TextView head = new TextView(this);
        head.setText("ON THIS PHONE");
        head.setTextSize(10f);
        head.setLetterSpacing(0.14f);
        head.setTextColor(MUTED);
        head.setPadding(dp(2), dp(4), 0, dp(8));
        recentBox.addView(head);
        int shown = Math.min(6, files.length);
        for (int i = 0; i < shown; i++) {
            final File f = files[i];
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.HORIZONTAL);
            card.setGravity(Gravity.CENTER_VERTICAL);
            card.setBackground(rounded(CARD, 16));
            card.setPadding(dp(10), dp(10), dp(10), dp(10));
            card.setOnClickListener(v -> openEditor(f));

            ImageView thumb = new ImageView(this);
            thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
            thumb.setBackground(rounded(0xFF0B0E12, 10));
            card.addView(thumb, new LinearLayout.LayoutParams(dp(58), dp(58)));
            Thumbs.load(f, 0, thumb, dp(58));

            LinearLayout text = new LinearLayout(this);
            text.setOrientation(LinearLayout.VERTICAL);
            text.setPadding(dp(12), 0, dp(8), 0);
            TextView name = new TextView(this);
            name.setText(sessionLabel(f));
            name.setTextSize(15f);
            name.setTextColor(TEXT);
            name.setTypeface(name.getTypeface(), android.graphics.Typeface.BOLD);
            final TextView meta = new TextView(this);
            meta.setText(sizeOf(f.length()));
            meta.setTextSize(11f);
            meta.setTextColor(MUTED);
            meta.setPadding(0, dp(4), 0, 0);
            text.addView(name);
            text.addView(meta);
            card.addView(text, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            Button review = new Button(this);
            review.setText("Review");
            review.setAllCaps(false);
            review.setTextSize(12f);
            review.setTextColor(Color.BLACK);
            review.setBackground(rounded(ACCENT, 18));
            review.setOnClickListener(v -> openEditor(f));
            card.addView(review, new LinearLayout.LayoutParams(dp(84), dp(36)));

            // Opening each file to read its length is real work on a 4K
            // recording, so it happens off the UI thread and lands after.
            new Thread(() -> {
                String length = lengthOf(f);
                ui.post(() -> meta.setText(length + "  \u00b7  " + sizeOf(f.length())));
            }).start();

            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cp.bottomMargin = dp(8);
            recentBox.addView(card, cp);

        }

        LinearLayout tip = new LinearLayout(this);
        tip.setOrientation(LinearLayout.VERTICAL);
        tip.setBackground(rounded(0xFF12181A, 16));
        tip.setPadding(dp(14), dp(12), dp(14), dp(12));
        TextView tipHead = new TextView(this);
        tipHead.setText("FILMING TIP");
        tipHead.setTextSize(10f);
        tipHead.setLetterSpacing(0.14f);
        tipHead.setTextColor(ACCENT);
        TextView tipBody = new TextView(this);
        tipBody.setText("30-60 seconds of clear forehands, backhands and serves, filmed from "
                + "behind the baseline, unlocks the stroke split.");
        tipBody.setTextSize(12f);
        tipBody.setTextColor(MUTED);
        tipBody.setPadding(0, dp(6), 0, 0);
        tip.addView(tipHead);
        tip.addView(tipBody);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.topMargin = dp(6);
        recentBox.addView(tip, tp);
    }

    /** "31 Dec · 12:04" out of a camera file name, or the name itself. */
    private static String sessionLabel(File f) {
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("PXL_(\\d{4})(\\d{2})(\\d{2})_(\\d{2})(\\d{2})")
                .matcher(f.getName());
        if (m.find()) {
            String[] months = {"Jan", "Feb", "Mar", "Apr", "May", "Jun",
                    "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"};
            int month = Integer.parseInt(m.group(2));
            if (month >= 1 && month <= 12) {
                return Integer.parseInt(m.group(3)) + " " + months[month - 1]
                        + "  \u00b7  " + m.group(4) + ":" + m.group(5);
            }
        }
        String name = f.getName();
        return name.endsWith(".mp4") ? name.substring(0, name.length() - 4) : name;
    }

    private static String sizeOf(long bytes) {
        if (bytes >= 1024L * 1024L * 1024L) {
            return String.format(java.util.Locale.UK, "%.1f GB", bytes / (1024.0 * 1024.0 * 1024.0));
        }
        if (bytes >= 1024L * 1024L) {
            return String.format(java.util.Locale.UK, "%d MB", bytes / (1024L * 1024L));
        }
        return String.format(java.util.Locale.UK, "%d KB", Math.max(1, bytes / 1024L));
    }

    private static String lengthOf(File f) {
        android.media.MediaMetadataRetriever retriever = new android.media.MediaMetadataRetriever();
        try {
            retriever.setDataSource(f.getAbsolutePath());
            String ms = retriever.extractMetadata(
                    android.media.MediaMetadataRetriever.METADATA_KEY_DURATION);
            if (ms != null) {
                long seconds = Long.parseLong(ms) / 1000L;
                return String.format(java.util.Locale.UK, "%d:%02d",
                        seconds / 60, seconds % 60);
            }
        } catch (RuntimeException ignored) {
        } finally {
            try {
                retriever.release();
            } catch (java.io.IOException | RuntimeException ignored) {
            }
        }
        return "\u2014";
    }



    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        workDir = new File(getExternalFilesDir(null), "rallylens");
        //noinspection ResultOfMethodCallIgnored
        workDir.mkdirs();
        setContentView(buildUi());
        say("Point the phone at the court, or pick a video. "
                + "Then mark the rallies and the app cuts them out.");
    }

    // Palette: dark court at night, one accent for the thing to press.
    private static final int BG = 0xFF0E1116;
    private static final int CARD = 0xFF171C23;
    private static final int TEXT = 0xFFF2F5F7;
    private static final int MUTED = 0xFF8A94A0;
    private static final int ACCENT = 0xFFC6FF00;

    private View buildUi() {
        FrameLayout content = new FrameLayout(this);
        LinearLayout root = new LinearLayout(this);
        normalLayer = root;
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(dp(20), dp(18), dp(20), dp(12));

        TextView title = new TextView(this);
        title.setText("RallyLens");
        title.setTextSize(30f);
        title.setTypeface(title.getTypeface(), android.graphics.Typeface.BOLD);
        title.setTextColor(ACCENT);
        titleView = title;
        root.addView(title);

        TextView subtitle = new TextView(this);
        subtitle.setText("Record a match, or pick one you already have. "
                + "The rallies are cut out on the phone.");
        subtitle.setTextSize(13f);
        subtitle.setTextColor(MUTED);
        subtitle.setPadding(0, dp(4), 0, dp(14));
        subtitleView = subtitle;
        root.addView(subtitle);

        recentBox = new LinearLayout(this);
        recentBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(recentBox);

        // Filming is its own layer: the preview takes the whole screen, with
        // Stop over it, so the court fills the frame he is looking at.
        FrameLayout filming = new FrameLayout(this);
        filming.setBackgroundColor(Color.BLACK);
        filming.setVisibility(View.GONE);
        filmingLayer = filming;
        previewHolder = filming;

        previewView = new AutoFitTextureView(this);
        FrameLayout.LayoutParams previewParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        previewParams.gravity = Gravity.CENTER;
        filming.addView(previewView, previewParams);

        guides = new CourtGuides(this);
        filming.addView(guides, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        filmStatus = new TextView(this);
        filmStatus.setTextColor(TEXT);
        filmStatus.setTextSize(14f);
        filmStatus.setPadding(dp(20), dp(16), dp(20), 0);
        // Readable over a bright court as well as a dark one.
        filmStatus.setShadowLayer(6f, 0f, 2f, 0xE6000000);
        FrameLayout.LayoutParams filmStatusParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP);
        // The elapsed clock sits top right, so the line of text stops short of it.
        filmStatusParams.rightMargin = dp(84);
        filming.addView(filmStatus, filmStatusParams);

        filmElapsed = new TextView(this);
        filmElapsed.setTextSize(16f);
        filmElapsed.setTextColor(TEXT);
        filmElapsed.setShadowLayer(6f, 0f, 2f, 0xE6000000);
        filmElapsed.setVisibility(View.GONE);
        FrameLayout.LayoutParams elapsedParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.END);
        elapsedParams.setMargins(0, dp(16), dp(20), 0);
        filming.addView(filmElapsed, elapsedParams);

        countdownText = new TextView(this);
        countdownText.setTextSize(96f);
        countdownText.setTextColor(ACCENT);
        countdownText.setShadowLayer(10f, 0f, 3f, 0xE6000000);
        countdownText.setVisibility(View.GONE);
        filming.addView(countdownText, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));

        countdownRow = new LinearLayout(this);
        countdownRow.setOrientation(LinearLayout.HORIZONTAL);
        countdownRow.setVisibility(View.GONE);
        String[] labels = {"No countdown", "3 s", "5 s", "10 s"};
        final int[] values = {0, 3, 5, 10};
        for (int i = 0; i < labels.length; i++) {
            final int seconds = values[i];
            Button chip = new Button(this);
            chip.setText(labels[i]);
            chip.setTextSize(12f);
            chip.setAllCaps(false);
            chip.setTextColor(TEXT);
            chip.setBackground(rounded(0xCC1B211D, 18));
            chip.setPadding(dp(10), 0, dp(10), 0);
            chip.setOnClickListener(v -> setCountdown(seconds));
            LinearLayout.LayoutParams chipParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(40));
            chipParams.rightMargin = dp(8);
            countdownRow.addView(chip, chipParams);
            countdownChips.add(chip);
        }
        FrameLayout.LayoutParams countdownParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        countdownParams.setMargins(0, 0, 0, dp(96));
        filming.addView(countdownRow, countdownParams);

        stopButton = new Button(this);
        stopButton.setText("Stop");
        stopButton.setTextSize(18f);
        stopButton.setTextColor(Color.BLACK);
        stopButton.setAllCaps(false);
        stopButton.setBackground(rounded(ACCENT, 28));
        stopButton.setOnClickListener(v -> onStopClicked());
        FrameLayout.LayoutParams stopParams = new FrameLayout.LayoutParams(dp(180), dp(56),
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        stopParams.bottomMargin = dp(24);
        filming.addView(stopButton, stopParams);

        // ---- the setup check lives over the standby preview
        setupPanel = new LinearLayout(this);
        setupPanel.setOrientation(LinearLayout.VERTICAL);
        setupPanel.setBackground(rounded(0xCC0B0F0D, 16));
        setupPanel.setPadding(dp(14), dp(12), dp(14), dp(12));
        TextView setupTitle = new TextView(this);
        setupTitle.setText("SETUP CHECK");
        setupTitle.setTextSize(10f);
        setupTitle.setLetterSpacing(0.14f);
        setupTitle.setTextColor(MUTED);
        setupPanel.addView(setupTitle);
        setupRows = new TextView[4];
        for (int i = 0; i < setupRows.length; i++) {
            TextView row = new TextView(this);
            row.setTextSize(12f);
            row.setTextColor(TEXT);
            row.setPadding(0, dp(6), 0, 0);
            setupRows[i] = row;
            setupPanel.addView(row);
        }
        FrameLayout.LayoutParams panelParams = new FrameLayout.LayoutParams(
                dp(300), ViewGroup.LayoutParams.WRAP_CONTENT);
        panelParams.gravity = Gravity.TOP | Gravity.START;
        panelParams.setMargins(dp(12), dp(12), 0, 0);
        filming.addView(setupPanel, panelParams);

        setupPill = new TextView(this);
        setupPill.setTextSize(12f);
        setupPill.setTextColor(Color.BLACK);
        setupPill.setBackground(rounded(ACCENT, 16));
        setupPill.setPadding(dp(12), dp(8), dp(12), dp(8));
        setupPill.setVisibility(View.GONE);
        setupPill.setOnClickListener(v -> {
            setupOpen = true;
            setupPill.setVisibility(View.GONE);
            setupPanel.setVisibility(View.VISIBLE);
            setupCheck.rearm();
        });
        FrameLayout.LayoutParams pillParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pillParams.gravity = Gravity.TOP | Gravity.END;
        pillParams.setMargins(0, dp(10), dp(10), 0);
        filming.addView(setupPill, pillParams);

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

        // The list belongs under the buttons, not above them.
        root.removeView(recentBox);
        root.addView(recentBox, root.indexOfChild(importButton) + 1);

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

        // A spacer keeps the buttons up top on a tall screen.
        spacer = new View(this);
        root.addView(spacer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        content.addView(root, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        content.addView(filming, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return content;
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
        if (openingCamera) {
            return;
        }
        if (standby) {
            stopSetupPreview();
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
                say("Camera and microphone access are needed to record a match.");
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
        // Record no longer starts anything: it opens the standby preview so he
        // can frame the court and see the setup check before deciding to film.
        enterLandscape();
        standby = true;
        countingDown = false;
        recordStartedAt = 0;
        currentRecording = null;
        filmElapsed.setVisibility(View.GONE);
        filmElapsed.setText("0:00");
        countdownRow.setVisibility(View.VISIBLE);
        setupPanel.setVisibility(View.VISIBLE);
        setupPill.setVisibility(View.GONE);
        setupOpen = true;
        stopButton.setText("Start recording");
        stopButton.setEnabled(true);
        // The panel and the guides carry the guidance here; the status line
        // would sit on top of them.
        filmStatus.setVisibility(View.GONE);
        say("Frame the court, then start. The setup check runs while you wait.");
        setCountdown(countdownSeconds);
        startSetupPreview();
    }

    /** He tapped Start: count down if he asked for one, then film. */
    private void beginRecording() {
        if (countingDown) {
            return;
        }
        long free = freeBytes();
        if (free < MIN_FREE_BYTES) {
            say("Not enough free space to record: "
                    + megabytes(free) + " MB free, need at least 500 MB.");
            return;
        }
        if (free < COMFORTABLE_FREE_BYTES) {
            long minutes = (long) (free / BYTES_PER_SECOND / 60);
            toast("Only " + (free / (1024L * 1024 * 1024)) + " GB free: about "
                    + minutes + " minutes of 4K");
        }
        if (countdownSeconds <= 0) {
            reallyStart();
            return;
        }
        countingDown = true;
        stopButton.setText("Cancel");
        countdownRow.setVisibility(View.GONE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        countdownText.setVisibility(View.VISIBLE);
        final int[] left = {countdownSeconds};
        countdownText.setText(String.valueOf(left[0]));
        final Handler h = new Handler(Looper.getMainLooper());
        final Runnable[] tick = new Runnable[1];
        tick[0] = () -> {
            if (!countingDown) {
                return;
            }
            left[0]--;
            if (left[0] > 0) {
                countdownText.setText(String.valueOf(left[0]));
                beep(false);
                h.postDelayed(tick[0], 1000);
            } else {
                countdownText.setVisibility(View.GONE);
                countingDown = false;
                beep(true);
                reallyStart();
            }
        };
        beep(false);
        h.postDelayed(tick[0], 1000);
    }

    private void cancelCountdown() {
        countingDown = false;
        countdownText.setVisibility(View.GONE);
        countdownRow.setVisibility(View.VISIBLE);
        stopButton.setText("Start recording");
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        say("Countdown cancelled.");
    }

    /** The camera hands over from preview to recorder, then the file starts. */
    private void reallyStart() {
        stopSetupPreview();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        currentRecording = new File(workDir, "match-" + stamp() + ".mp4");
        standby = false;
        countdownRow.setVisibility(View.GONE);
        setupPanel.setVisibility(View.GONE);
        guides.setVisibility(View.GONE);
        filmElapsed.setVisibility(View.VISIBLE);
        filmStatus.setVisibility(View.VISIBLE);
        stopButton.setText("Stop");
        say("Starting…");
        openingCamera = true;
        ui.removeCallbacks(openCameraTask);
        ui.postDelayed(openCameraTask, 0);
    }

    private void beep(boolean last) {
        try {
            if (chime == null) {
                chime = new ToneGenerator(AudioManager.STREAM_MUSIC, 80);
            }
            chime.startTone(last ? ToneGenerator.TONE_PROP_ACK : ToneGenerator.TONE_PROP_BEEP,
                    last ? 180 : 90);
        } catch (RuntimeException ignored) {
        }
    }

    private void setCountdown(int seconds) {
        countdownSeconds = seconds;
        for (int i = 0; i < countdownChips.size(); i++) {
            Button chip = countdownChips.get(i);
            boolean on = (i == 0 && seconds == 0) || (i == 1 && seconds == 3)
                    || (i == 2 && seconds == 5) || (i == 3 && seconds == 10);
            chip.setBackground(rounded(on ? ACCENT : 0xCC1B211D, 18));
            chip.setTextColor(on ? Color.BLACK : TEXT);
        }
    }

    private void openCamera() {
        // Opening stays "in progress" until the camera answers: a stop in that
        // window has to cancel, not race a session that is about to appear.
        if (currentRecording == null || !openingCamera) {
            return;
        }
        final Camera2Recorder[] self = new Camera2Recorder[1];
        self[0] = new Camera2Recorder(this, previewView, new Camera2Recorder.Listener() {
            @Override
            public void onRecordingStarted() {
                if (recorder != self[0]) {
                    // A callback from a recording that was already cancelled.
                    return;
                }
                openingCamera = false;
                stopButton.setText("Stop");
                recordStartedAt = System.currentTimeMillis();
                elapsedHandler.removeCallbacks(elapsedTick);
                elapsedHandler.post(elapsedTick);
                say("Recording. Prop the phone at the side of the court, whole court in frame.");
            }

            @Override
            public void onError(String message) {
                if (recorder != self[0]) {
                    // Never let an old failure clear the recorder he is using now.
                    return;
                }
                // The recorder has already closed its camera, session and thread.
                openingCamera = false;
                recorder = null;
                leaveLandscape();
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                recordButton.setText("Record");
                say(message);
                if (currentRecording != null && currentRecording.exists() && currentRecording.length() > 0) {
                    openEditor(currentRecording);
                }
            }
        });
        recorder = self[0];
        recorder.start(currentRecording);
    }

    private void stopRecording() {
        if (closing) {
            return;
        }
        ui.removeCallbacks(openCameraTask);
        openingCamera = false;
        final Camera2Recorder closingRecorder = recorder;
        // Drop our reference first: anything the old recorder says now is stale.
        recorder = null;
        closing = true;
        stopButton.setEnabled(false);
        if (closingRecorder == null) {
            afterRecordingClosed();
            return;
        }
        // Close the camera, then change the screen: the preview view must outlive
        // the surface it is showing, and the MP4 is only playable once closed.
        closingRecorder.stop(this::afterRecordingClosed);
    }

    private void afterRecordingClosed() {
        closing = false;
        recordStartedAt = 0;
        elapsedHandler.removeCallbacks(elapsedTick);
        filmElapsed.setVisibility(View.GONE);
        guides.setVisibility(View.VISIBLE);
        stopButton.setEnabled(true);
        leaveLandscape();
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        recordButton.setText("Record");
        if (currentRecording == null || !currentRecording.exists() || currentRecording.length() == 0) {
            say("Nothing was recorded.");
            return;
        }
        say("Saved " + currentRecording.getName() + ". Mark the rallies…");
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
                say("That video is " + megabytes(size) + " MB and there is only "
                        + megabytes(free) + " MB free. Free some space first.");
                return;
            }
            busy = true;
            progressBar.setVisibility(View.VISIBLE);
            say("Copying " + name + "…");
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
                        say("Could not copy that video: " + e.getMessage());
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

    // ------------------------------------------------------------------ misc


    private void finishWith(String message) {
        busy = false;
        progressBar.setVisibility(View.GONE);
        say(message);
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private static final long BYTES_PER_SECOND = 1_250_000L; // 10 Mbps
    private static final long MIN_FREE_BYTES = 500L * 1024 * 1024;
    private static final long COMFORTABLE_FREE_BYTES = 4L * 1024 * 1024 * 1024;

    long freeBytes() {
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

    /** Turn the screen landscape for filming, either way round the phone is held. */
    private void enterLandscape() {
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        // Filming is the preview: the whole screen is the camera, Stop sits on it.
        normalLayer.setVisibility(View.GONE);
        filmingLayer.setVisibility(View.VISIBLE);
    }

    /** Hand rotation back to the phone once filming is over. */
    private void leaveLandscape() {
        standby = false;
        countingDown = false;
        stopSetupPreview();
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        filmingLayer.setVisibility(View.GONE);
        normalLayer.setVisibility(View.VISIBLE);
    }

    /** Say something on whichever screen he is looking at. */
    private void say(String text) {
        statusView.setText(text);
        if (filmStatus != null) {
            filmStatus.setText(text);
        }
    }

    /** Stop, or cancel a recording that has not opened the camera yet. */
    private void onStopClicked() {
        if (standby) {
            if (countingDown) {
                cancelCountdown();
            } else {
                beginRecording();
            }
            return;
        }
        if (openingCamera) {
            cancelOpening();
            return;
        }
        stopRecording();
    }

    /** Stopped before the camera ever opened: close anything it left open. */
    private void cancelOpening() {
        if (closing) {
            return;
        }
        ui.removeCallbacks(openCameraTask);
        openingCamera = false;
        final Camera2Recorder closingRecorder = recorder;
        recorder = null;
        final File file = currentRecording;
        currentRecording = null;
        closing = true;
        stopButton.setEnabled(false);
        Runnable done = () -> {
            closing = false;
            stopButton.setEnabled(true);
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            leaveLandscape();
            if (file != null && file.exists() && file.length() > 0) {
                // It had started after all: his footage is never thrown away.
                currentRecording = file;
                say("Saved " + file.getName() + ". Mark the rallies…");
                openEditor(file);
            } else {
                if (file != null) {
                    //noinspection ResultOfMethodCallIgnored
                    file.delete();
                }
                say("Nothing was recorded.");
            }
        };
        if (closingRecorder == null) {
            done.run();
        } else {
            closingRecorder.stop(done);
        }
    }

    private static String stamp() {
        return new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.UK).format(new Date());
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (recorder != null) {
            recorder.onDisplayChanged();
        }
    }

    @Override
    protected void onPause() {
        // Never hold the camera while he is elsewhere in the app.
        stopSetupPreview();
        super.onPause();
    }

    @Override
    protected void onStop() {
        // Screen locked, a call arrived, or he switched apps: stop and keep the
        // recording instead of leaving an unfinished file behind.
        if (recorder != null && recorder.isRecording()) {
            stopRecording();
        } else if (openingCamera) {
            cancelOpening();
        }
        ui.removeCallbacks(openCameraTask);
        openingCamera = false;
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        stopSetupPreview();
        if (chime != null) {
            chime.release();
            chime = null;
        }
        if (recorder != null) {
            recorder.stop();
            recorder = null;
        }
        super.onDestroy();
    }
}
