package com.sudiq.rallylens;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaMetadataRetriever;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.MediaController;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import android.graphics.SurfaceTexture;
import android.view.Surface;
import android.view.TextureView;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Where the rallies get marked. The phone cannot find rallies by itself yet, so
 * he marks them: the timeline shows the loudness trace and the likely hits, the
 * playhead scrubs, and two buttons drop the in and out points. The detector's
 * guesses are drawn faintly as a starting point he can keep or ignore.
 */
public class EditorActivity extends Activity implements TimelineView.Listener {

    public static final String EXTRA_SOURCE = "source";

    private static final int BG = 0xFF0E1116;
    private static final int CARD = 0xFF171C23;
    private static final int TEXT = 0xFFF2F5F7;
    private static final int MUTED = 0xFF8A94A0;
    private static final int ACCENT = 0xFFC6FF00;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<TimelineView.Clip> clips = new ArrayList<>();
    private final List<File> cut = new ArrayList<>();

    private File source;
    private double durationS = 0;
    /** How far the picture has to be turned to stand up, from the file's own metadata. */
    private int rotationDeg = 0;
    /** When the audio pass last reported progress, so a stall can be told from slow work. */
    private volatile long lastProgressAt = 0L;
    /** Set when the sound pass is skipped: the decode stops at the next buffer. */
    private volatile boolean analysisCancelled = false;
    /**
     * The picture pass never runs by itself. A silent clip used to start it
     * automatically, which put suggestions on screen nobody asked for.
     */
    private static final boolean AUTO_PICTURE = false;
    private float[] loudness;
    private List<Double> hitTimes = new ArrayList<>();

    private TextureView video;
    private MediaPlayer player;
    /** Turn asked for with the rotate button, on top of the file's own hint. */
    private int userRotation = 0;
    private final List<TimelineView.Clip> suggestions = new ArrayList<>();
    /** Strikes behind each suggestion, so a thin one can be spotted at a glance. */
    private final List<Integer> suggestionHits = new ArrayList<>();
    /** When playing one suggestion, stop at this second. */
    private double playUntil = -1;
    private final List<Double> cutSeconds = new ArrayList<>();
    private TimelineView timeline;
    private TextView status;
    private TextView summary;
    private TextView inOut;
    private ProgressBar progress;
    private LinearLayout results;
    private Button playButton;
    private Button cutButton;
    private Button saveButton;
    private Button suggestButton;
    private Button rotateButton;
    private Button dropWeakButton;
    /** 0 = recording order, 1 = most hits first, 2 = longest first. */
    private int sortMode = 0;
    /** Hide suggestions with fewer hits than this; 0 shows everything. */
    private int minHits = 0;
    private Button sortButton;
    private Button filterButton;
    private Button clearButton;
    /** True while a cut is running: everything that touches the clip lists waits. */
    private volatile boolean cutting = false;
    private TextView clipTotal;
    private CheckBox poseSwitch;
    private volatile boolean poseCancelled = false;
    private Button pictureButton;
    private double pendingStart = -1;
    private boolean playing;
    private boolean pictureRunning;

    /**
     * While it plays, the playhead has to move with it. Without this the
     * timeline sat at whatever was last tapped, which reads as a dead slider.
     */
    private final Runnable followPlayback = new Runnable() {
        @Override
        public void run() {
            if (!playing || video == null) {
                return;
            }
            currentPlayhead = positionMs() / 1000.0;
            timeline.setPlayhead(currentPlayhead);
            updateInOut();
            if (playUntil > 0 && currentPlayhead >= playUntil) {
                pausePlayer();
                playing = false;
                playUntil = -1;
                playButton.setText("Play");
                return;
            }
            ui.postDelayed(this, 100);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String path = getIntent().getStringExtra(EXTRA_SOURCE);
        if (path == null || !new File(path).exists()) {
            finish();
            return;
        }
        source = new File(path);
        setContentView(buildUi());
        loadMedia();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable rounded(int colour, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(colour);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(dp(16), dp(14), dp(16), dp(10));

        TextView title = new TextView(this);
        title.setText("Mark the rallies");
        title.setTextSize(24f);
        title.setTypeface(title.getTypeface(), android.graphics.Typeface.BOLD);
        title.setTextColor(TEXT);
        root.addView(title);

        TextView hint = new TextView(this);
        hint.setText("Tap the timeline to scrub. Rally start and Rally end. The yellow ticks are likely hits.");
        hint.setTextSize(12f);
        hint.setTextColor(MUTED);
        hint.setPadding(0, dp(3), 0, dp(10));
        root.addView(hint);

        FrameLayout videoHolder = new FrameLayout(this);
        videoHolder.setBackgroundColor(Color.BLACK);
        video = new TextureView(this);
        // Centre the picture in its box: a portrait clip pinned to the top left
        // of a wide holder is what "the video looks weird" was.
        FrameLayout.LayoutParams videoParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        videoParams.gravity = Gravity.CENTER;
        videoHolder.addView(video, videoParams);
        root.addView(videoHolder, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        timeline = new TimelineView(this);
        timeline.setListener(this);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(132));
        tl.topMargin = dp(10);
        root.addView(timeline, tl);

        LinearLayout infoRow = new LinearLayout(this);
        infoRow.setOrientation(LinearLayout.HORIZONTAL);
        infoRow.setGravity(Gravity.CENTER_VERTICAL);
        infoRow.setPadding(0, dp(8), 0, dp(2));
        inOut = new TextView(this);
        inOut.setTextSize(12f);
        inOut.setTextColor(MUTED);
        inOut.setSingleLine(true);
        inOut.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams infoParams = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        infoParams.rightMargin = dp(10);
        infoRow.addView(inOut, infoParams);
        pictureButton = new Button(this);
        pictureButton.setText("Picture");
        pictureButton.setTextSize(12f);
        pictureButton.setAllCaps(false);
        pictureButton.setTextColor(TEXT);
        pictureButton.setBackground(rounded(CARD, 10));
        pictureButton.setOnClickListener(v -> suggestFromPicture());
        pictureButton.setPadding(dp(14), 0, dp(14), 0);
        pictureButton.setMinWidth(dp(84));
        LinearLayout.LayoutParams picParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(36));
        infoRow.addView(pictureButton, picParams);
        root.addView(infoRow);

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setPadding(0, dp(6), 0, 0);
        row1.addView(button("◀ hit", () -> jumpHit(-1), 0.8f, CARD, TEXT));
        playButton = button("Play", this::togglePlay, 1f, CARD, TEXT);
        row1.addView(playButton);
        row1.addView(button("hit ▶", () -> jumpHit(1), 0.8f, CARD, TEXT));
        root.addView(row1);

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setPadding(0, dp(8), 0, 0);
        row2.addView(button("Rally start", this::setIn, 1f, CARD, TEXT));
        row2.addView(button("Rally end", this::setOut, 1f, CARD, TEXT));
        row2.addView(button("Delete rally", this::deleteSelected, 1f, CARD, MUTED));
        root.addView(row2);

        summary = new TextView(this);
        summary.setTextSize(13f);
        summary.setTextColor(TEXT);
        summary.setPadding(0, dp(10), 0, dp(2));
        root.addView(summary);

        status = new TextView(this);
        status.setTextSize(12f);
        status.setTextColor(MUTED);
        status.setOnClickListener(v -> skipAnalysis());
        status.setPadding(0, dp(2), 0, dp(4));
        root.addView(status);

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        progress.setVisibility(View.GONE);
        root.addView(progress, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(5)));

        LinearLayout row3 = new LinearLayout(this);
        row3.setOrientation(LinearLayout.HORIZONTAL);
        row3.setPadding(0, dp(8), 0, 0);
        cutButton = button("Cut rallies", this::cutAll, 1.6f, ACCENT, Color.BLACK);
        saveButton = button("Save to gallery", this::saveAll, 1f, CARD, ACCENT);
        saveButton.setEnabled(false);
        row3.addView(cutButton);
        row3.addView(saveButton);
        root.addView(row3);

        LinearLayout row4 = new LinearLayout(this);
        row4.setOrientation(LinearLayout.HORIZONTAL);
        row4.setPadding(0, dp(8), 0, 0);
        suggestButton = button("Cut all suggestions", this::cutSuggestions, 1.5f, CARD, ACCENT);
        suggestButton.setEnabled(false);
        rotateButton = button("Rotate picture", this::rotatePicture, 1f, CARD, TEXT);
        dropWeakButton = button("Drop weak", this::dropWeak, 1f, CARD, MUTED);
        dropWeakButton.setEnabled(false);
        suggestButton.setTextSize(13f);
        dropWeakButton.setTextSize(13f);
        rotateButton.setTextSize(13f);
        row4.addView(suggestButton);
        row4.addView(dropWeakButton);
        row4.addView(rotateButton);
        root.addView(row4);

        LinearLayout row5 = new LinearLayout(this);
        row5.setOrientation(LinearLayout.HORIZONTAL);
        row5.setPadding(0, dp(6), 0, 0);
        sortButton = button("Sort: time", this::cycleSort, 1.15f, CARD, TEXT);
        filterButton = button("Hits: any", this::cycleFilter, 1f, CARD, TEXT);
        clearButton = button("Clear clips", this::clearClips, 1f, CARD, MUTED);
        sortButton.setTextSize(12f);
        filterButton.setTextSize(12f);
        clearButton.setTextSize(12f);
        clearButton.setEnabled(false);
        row5.addView(sortButton);
        row5.addView(filterButton);
        row5.addView(clearButton);
        root.addView(row5);

        clipTotal = new TextView(this);
        clipTotal.setTextSize(12f);
        clipTotal.setTextColor(MUTED);
        clipTotal.setPadding(0, dp(6), 0, 0);
        root.addView(clipTotal);

        // Off by default: nothing reads the picture unless this is turned on.
        poseSwitch = new CheckBox(this);
        poseSwitch.setText("Body tracking (experimental)");
        poseSwitch.setChecked(false);
        poseSwitch.setTextSize(12f);
        poseSwitch.setTextColor(MUTED);
        poseSwitch.setOnCheckedChangeListener((b, checked) -> {
            if (checked) {
                startPoseScan();
            } else {
                poseCancelled = true;
                status.setText("Body tracking off.");
            }
        });
        root.addView(poseSwitch);

        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        results = new LinearLayout(this);
        results.setOrientation(LinearLayout.VERTICAL);
        results.setPadding(0, dp(8), 0, dp(16));
        scroll.addView(results);
        // The list shares the leftover height with the picture, so neither is
        // ever pushed off the bottom of the screen; it scrolls when long.
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 2.0f));

        return root;
    }

    private Button button(String label, Runnable action, float weight, int bg, int fg) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(14f);
        b.setTextColor(fg);
        b.setBackground(rounded(bg, 12));
        b.setOnClickListener(v -> action.run());
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0,
                dp(46), weight);
        p.rightMargin = dp(6);
        b.setLayoutParams(p);
        return b;
    }

    // ------------------------------------------------------------- media load

    private void loadMedia() {
        video.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override
            public void onSurfaceTextureAvailable(SurfaceTexture st, int width, int height) {
                openPlayer(new Surface(st));
            }

            @Override
            public void onSurfaceTextureSizeChanged(SurfaceTexture st, int width, int height) {
                applyVideoRotation(rotationDeg);
            }

            @Override
            public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
                releasePlayer();
                return true;
            }

            @Override
            public void onSurfaceTextureUpdated(SurfaceTexture st) {
            }
        });
        if (video.isAvailable()) {
            openPlayer(new Surface(video.getSurfaceTexture()));
        }
    }

    /** Skip the sound pass: the rallies can be marked by eye, and the decode stops. */
    private void skipAnalysis() {
        if (!status.getText().toString().startsWith("Reading the sound")
                && !status.getText().toString().startsWith("Still reading")) {
            return;
        }
        analysisCancelled = true;
        status.setText("Sound reading skipped: mark the rallies by eye.");
    }

    /**
     * Which length to trust. The player can report nonsense on long or
     * still-being-written files; the container's own duration is the arbiter
     * when the two disagree by more than a second or the player says nothing.
     */
    static double chooseDuration(double playerS, double fileS) {
        if (fileS > 0 && (playerS <= 0.5 || Math.abs(fileS - playerS) > 1.0)) {
            return fileS;
        }
        return playerS > 0 ? playerS : Math.max(0, fileS);
    }

    static double resolveDuration(double playerS, File file) {
        return chooseDuration(playerS, metadataDurationSeconds(file));
    }

    static double metadataDurationSeconds(File file) {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(file.getAbsolutePath());
            String ms = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            return ms == null ? 0 : Long.parseLong(ms) / 1000.0;
        } catch (Exception e) {
            return 0;
        } finally {
            try {
                r.release();
            } catch (Exception ignored) {
            }
        }
    }

    /** 0, 90, 180 or 270, whatever the file claims. */
    static int normaliseRotation(int degrees) {
        int d = degrees % 360;
        if (d < 0) {
            d += 360;
        }
        return (d == 90 || d == 180 || d == 270) ? d : 0;
    }

    static int rotationOf(File file) {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(file.getAbsolutePath());
            String deg = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION);
            return deg == null ? 0 : normaliseRotation(Integer.parseInt(deg));
        } catch (Exception e) {
            return 0;
        } finally {
            try {
                r.release();
            } catch (Exception ignored) {
            }
        }
    }

    /**
     * A VideoView ignores the rotation hint in the file, so a landscape
     * recording made with the phone held upright played sideways. Turn the
     * view, and swap its width and height so the picture is not cropped.
     */
    private void openPlayer(Surface surface) {
        releasePlayer();
        try {
            player = new MediaPlayer();
            player.setSurface(surface);
            player.setDataSource(source.getAbsolutePath());
            player.setOnPreparedListener(mp -> {
                // The player's own answer is wrong often enough on long files (a
                // 30 minute recording came back as one second) that the file's
                // metadata gets the final say.
                durationS = resolveDuration(mp.getDuration() / 1000.0, source);
                applyVideoRotation(rotationOf(source) + userRotation);
                if (durationS <= 0.5) {
                    status.setText("Could not read this video's length. If it was just recorded, "
                            + "give it a moment and open it again.");
                }
                timeline.setPlayhead(0);
                updateInOut();
                updateSummary();
                loadAnalysis();
            });
            player.setOnCompletionListener(mp -> {
                playing = false;
                ui.removeCallbacks(followPlayback);
                playButton.setText("Play");
                currentPlayhead = durationS;
                timeline.setPlayhead(currentPlayhead);
                updateInOut();
            });
            player.prepareAsync();
        } catch (IOException | RuntimeException e) {
            status.setText("Could not open this video: " + e.getMessage());
        }
    }

    private void releasePlayer() {
        if (player != null) {
            try {
                player.release();
            } catch (RuntimeException ignored) {
            }
            player = null;
        }
    }

    /** Set by a test to report a position without a real player. */
    int testPositionMs = -1;

    private int positionMs() {
        if (testPositionMs >= 0) {
            return testPositionMs;
        }
        try {
            return player != null ? player.getCurrentPosition() : 0;
        } catch (IllegalStateException e) {
            return 0;
        }
    }

    private void pausePlayer() {
        try {
            if (player != null) {
                player.pause();
            }
        } catch (IllegalStateException ignored) {
        }
    }

    private void startPlayer() {
        try {
            if (player != null) {
                player.start();
            }
        } catch (IllegalStateException ignored) {
        }
    }

    private void seekPlayerMs(int ms) {
        try {
            if (player != null) {
                player.seekTo(ms);
            }
        } catch (IllegalStateException ignored) {
        }
    }

    private void applyVideoRotation(int degrees) {
        rotationDeg = normaliseRotation(degrees);
        if (video == null) {
            return;
        }
        video.post(() -> {
            View holder = (View) video.getParent();
            if (holder == null || holder.getWidth() == 0 || holder.getHeight() == 0) {
                return;
            }
            FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(
                    holder.getWidth(), holder.getHeight());
            if (rotationDeg == 90 || rotationDeg == 270) {
                p.width = holder.getHeight();
                p.height = holder.getWidth();
            }
            p.gravity = Gravity.CENTER;
            video.setLayoutParams(p);
            video.setRotation(rotationDeg);
        });
    }

    private void loadAnalysis() {
        analysisCancelled = false;
        status.setText("Reading the sound… tap to skip");
        lastProgressAt = System.currentTimeMillis();
        startStallWatch();
        new Thread(() -> {
            try {
                AudioAnalyzer.Result r = AudioAnalyzer.analyze(source,
                        new StrikeDetector.Config(), (fraction, label) -> {
                            if (analysisCancelled) {
                                throw new IllegalStateException("sound reading skipped");
                            }
                            lastProgressAt = System.currentTimeMillis();
                            final int pct = Math.max(0, Math.min(100, (int) (fraction * 100)));
                            ui.post(() -> {
                                if (!analysisCancelled) {
                                    status.setText("Reading the sound… " + pct + "% (tap to skip)");
                                }
                            });
                        });
                if (r.hasAudio && r.envDb.length > 0) {
                    loudness = StrikeDetector.toDb(r.envDb);
                    int[] strikes = StrikeDetector.findStrikes(r.envDb, new StrikeDetector.Config());
                    List<Double> hits = new ArrayList<>();
                    for (int f : strikes) {
                        hits.add(f * 0.01);
                    }
                    List<TimelineView.Clip> suggested = new ArrayList<>();
                    // The number on the row is the impacts inside the clip he
                    // actually gets: padding and the no-overlap clamp move the edges.
                    final List<Integer> counts = new ArrayList<>();
                    for (StrikeDetector.Rally rally : StrikeDetector.groupRallies(
                            strikes, 10f, durationS, new StrikeDetector.Config())) {
                        suggested.add(new TimelineView.Clip(rally.startS, rally.endS));
                        int inside = 0;
                        for (double hit : hits) {
                            if (hit >= rally.startS && hit <= rally.endS) {
                                inside++;
                            }
                        }
                        counts.add(inside);
                    }
                    final List<Double> hitCopy = hits;
                    final List<TimelineView.Clip> suggestCopy = suggested;
                    ui.post(() -> {
                        hitTimes = hitCopy;
                        timeline.setData(loudness, hitTimes, durationS);
                        timeline.setSuggestions(suggestCopy);
                        suggestions.clear();
                        suggestions.addAll(suggestCopy);
                        suggestionHits.clear();
                        suggestionHits.addAll(counts);
                        updateSuggestButton();
                        refreshResults();
                        status.setText(suggestCopy.isEmpty()
                                ? "No automatic suggestions: mark the rallies yourself."
                                : suggestCopy.size() + " suggestions in grey. Tap the timeline, then Rally start and Rally end.");
                    });
                } else {
                    // No usable sound. The picture pass exists, but it never
                    // starts itself: that is what put suggestions on screen
                    // nobody asked for.
                    ui.post(() -> {
                        status.setText(AUTO_PICTURE
                                ? "No sound in this clip: reading the picture…"
                                : "That video has no sound: mark the rallies by eye.");
                        if (AUTO_PICTURE) {
                            suggestFromPicture();
                        }
                    });
                }
            } catch (Exception e) {
                final boolean skipped = analysisCancelled;
                ui.post(() -> status.setText(skipped
                        ? "Sound reading skipped: mark the rallies by eye."
                        : "Could not read the sound: " + e.getMessage()));
            }
            loadFilmstrip();
        }).start();
    }

    /**
     * A 30 minute file takes a while to decode. Saying so beats a screen that
     * looks frozen; marking by eye works the whole time regardless.
     */
    private void startStallWatch() {
        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!isFinishing() && !analysisCancelled
                        && System.currentTimeMillis() - lastProgressAt > 8000
                        && status.getText().toString().startsWith("Reading the sound")) {
                    status.setText("Still reading the sound. You can mark rallies by eye meanwhile.");
                    return;
                }
                if (!isFinishing()) {
                    ui.postDelayed(this, 4000);
                }
            }
        }, 4000);
    }

    private void loadFilmstrip() {
        List<Bitmap> frames = new ArrayList<>();
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(source.getAbsolutePath());
            int cells = 8;
            for (int i = 0; i < cells; i++) {
                long us = (long) ((i + 0.5) / cells * durationS * 1_000_000L);
                frames.add(r.getScaledFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                        160, 90));
            }
        } catch (RuntimeException ignored) {
            // no filmstrip is fine; the trace still works
        } finally {
            try {
                r.release();
            } catch (RuntimeException | IOException ignored) {
            }
        }
        ui.post(() -> timeline.setFrames(frames));
    }

    // --------------------------------------------------------------- picture

    /**
     * Marks up the timeline from the picture alone. Suggestions, never cuts:
     * what he keeps is still his to choose.
     */
    private void suggestFromPicture() {
        if (pictureRunning || source == null) {
            return;
        }
        pictureRunning = true;
        pictureButton.setEnabled(false);
        status.setText("Reading the picture…");
        final double wantedFps = 4.0;
        new Thread(() -> {
            VisualScanner.Result result = VisualScanner.scan(source, wantedFps,
                    percent -> ui.post(() -> progress.setProgress(percent)));
            ui.post(() -> {
                pictureRunning = false;
                pictureButton.setEnabled(true);
                progress.setProgress(0);
                if (result.motion.length == 0) {
                    status.setText("Could not read this video's picture.");
                    return;
                }
                VisualCut.Config config = new VisualCut.Config();
                config.sampleRate = result.sampleRate;
                List<VisualCut.Span> spans = VisualCut.points(result.motion, config);
                List<TimelineView.Clip> suggested = new ArrayList<>();
                for (VisualCut.Span span : spans) {
                    suggested.add(new TimelineView.Clip(span.startS, span.endS));
                }
                timeline.setData(toTrace(result.motion), new ArrayList<>(), durationS);
                timeline.setSuggestions(suggested);
                suggestions.clear();
                suggestions.addAll(suggested);
                suggestionHits.clear();
                for (int i = 0; i < suggested.size(); i++) {
                    suggestionHits.add(0);
                }
                updateSuggestButton();
                refreshResults();
                status.setText(suggested.isEmpty()
                        ? "Nothing stood out in the picture: mark the rallies yourself."
                        : suggested.size() + " from the picture. Grey blocks; tap one to keep it.");
            });
        }).start();
    }

    /** The timeline draws a sound level, so the picture's movement is scaled to fit. */
    private static float[] toTrace(float[] motion) {
        float peak = 0.0001f;
        for (float v : motion) {
            peak = Math.max(peak, v);
        }
        float[] trace = new float[motion.length];
        for (int i = 0; i < motion.length; i++) {
            double norm = Math.min(1.0, Math.sqrt(Math.max(0, motion[i]) / peak));
            trace[i] = (float) (-70 + 60 * norm);
        }
        return trace;
    }

    // ---------------------------------------------------------------- actions

    private void togglePlay() {
        if (playing) {
            pausePlayer();
            playing = false;
            ui.removeCallbacks(followPlayback);
            playButton.setText("Play");
        } else {
            playUntil = -1;
            seekTo(currentPlayhead);
            startPlayer();
            playing = true;
            playButton.setText("Pause");
            ui.removeCallbacks(followPlayback);
            ui.post(followPlayback);
        }
    }

    private double timelinePlayhead() {
        return currentPlayhead;
    }

    private double currentPlayhead = 0;

    private void jumpHit(int direction) {
        if (hitTimes.isEmpty()) {
            toast("No hits detected in this video");
            return;
        }
        double now = currentPlayhead;
        double target = direction > 0 ? durationS : 0;
        if (direction > 0) {
            for (double t : hitTimes) {
                if (t > now + 0.2) {
                    target = t;
                    break;
                }
            }
        } else {
            for (int i = hitTimes.size() - 1; i >= 0; i--) {
                if (hitTimes.get(i) < now - 0.2) {
                    target = hitTimes.get(i);
                    break;
                }
            }
        }
        seekTo(target);
    }

    private void seekTo(double seconds) {
        currentPlayhead = Math.max(0, Math.min(durationS, seconds));
        timeline.setPlayhead(currentPlayhead);
        seekPlayerMs((int) (currentPlayhead * 1000));
        updateInOut();
    }

    private void setIn() {
        pendingStart = currentPlayhead;
        updateInOut();
        toast("In at " + TimelineView.clock(pendingStart));
    }

    private void setOut() {
        if (pendingStart < 0) {
            pendingStart = Math.max(0, currentPlayhead - 12);
        }
        double start = Math.min(pendingStart, currentPlayhead);
        double end = Math.max(pendingStart, currentPlayhead);
        if (end - start < 1) {
            toast("Mark at least a second: set in, scrub, then set out");
            return;
        }
        clips.add(new TimelineView.Clip(start, end));
        pendingStart = -1;
        timeline.setClips(clips);
        timeline.select(clips.size() - 1);
        updateSummary();
        updateInOut();
    }

    private void deleteSelected() {
        int i = timeline.selectedClip();
        if (i >= 0 && i < clips.size()) {
            clips.remove(i);
            timeline.setClips(clips);
            timeline.select(clips.isEmpty() ? -1 : clips.size() - 1);
            updateSummary();
        }
    }

    private void updateSummary() {
        double total = 0;
        for (TimelineView.Clip c : clips) {
            total += c.endS - c.startS;
        }
        summary.setText(clips.isEmpty()
                ? "No rallies marked yet"
                : clips.size() + (clips.size() == 1 ? " rally" : " rallies")
                        + "  ·  " + TimelineView.clock(total) + " total");
    }

    private void updateInOut() {
        String in = pendingStart >= 0 ? TimelineView.clock(pendingStart) : "—";
        inOut.setText("In " + in + "  ·  " + TimelineView.clock(currentPlayhead)
                + "   ·   " + (clips.isEmpty() ? "no rallies yet" : clips.size() + " marked"));
    }

    private void updateSuggestButton() {
        if (suggestButton == null) {
            return;
        }
        int n = visibleSuggestions().size();
        suggestButton.setText(n == 0 ? "Cut all" : "Cut all " + n);
        suggestButton.setEnabled(n > 0);
        int weak = 0;
        for (int hits : suggestionHits) {
            if (hits > 0 && hits <= 2) {
                weak++;
            }
        }
        if (dropWeakButton != null) {
            dropWeakButton.setText(weak == 0 ? "Drop weak" : "Drop " + weak + " weak");
            dropWeakButton.setEnabled(weak > 0);
        }
        updateSortLabels();
    }
    private void rotatePicture() {
        userRotation = (userRotation + 90) % 360;
        applyVideoRotation(rotationOf(source) + userRotation);
        toast("Picture turned " + rotationDeg + "° · clips cut now keep this turn");
    }
    /**
     * Reads the players' bodies and offers the points it saw as suggestions.
     * Nothing is cut, nothing is kept, and the switch starts off: this only
     * runs when somebody asks for it.
     */
    private void startPoseScan() {
        if (source == null) {
            return;
        }
        poseCancelled = false;
        status.setText("Reading the players… 0% (tap to skip)");
        final double framesPerSecond = 4.0;
        new Thread(() -> {
            try {
                List<PoseRallies.Frame> frames = PoseScanner.scan(source, framesPerSecond,
                        pct -> ui.post(() -> {
                            if (!poseCancelled) {
                                status.setText("Reading the players… " + pct + "% (tap to skip)");
                            }
                        }));
                if (poseCancelled) {
                    ui.post(() -> status.setText("Body tracking off."));
                    return;
                }
                List<PoseRallies.Span> spans = PoseRallies.candidates(frames, new PoseRallies.Config());
                List<TimelineView.Clip> found = new ArrayList<>();
                for (PoseRallies.Span span : spans) {
                    double start = Math.max(0, span.startS);
                    double end = Math.min(durationS, span.endS);
                    if (end - start >= 1.0) {
                        found.add(new TimelineView.Clip(start, end));
                    }
                }
                final int usable = PoseRallies.usableFrames(frames);
                ui.post(() -> {
                    suggestions.clear();
                    suggestions.addAll(found);
                    suggestionHits.clear();
                    for (int i = 0; i < found.size(); i++) {
                        suggestionHits.add(0);
                    }
                    timeline.setSuggestions(suggestions);
                    updateSuggestButton();
                    refreshResults();
                    status.setText(found.isEmpty()
                            ? "Body tracking found no points (players clear in " + usable + " frames)."
                            : found.size() + " from body tracking. Grey blocks; nothing is cut until you cut it.");
                });
            } catch (Exception e) {
                final String message = e.getMessage();
                ui.post(() -> status.setText("Body tracking failed: " + message));
            }
        }).start();
    }

    private void cutAll() {
        cutList(new ArrayList<>(clips), "rally");
    }
    private void cutSuggestions() {
        if (cutting) {
            toast("Still cutting the last lot");
            return;
        }
        List<Integer> visible = visibleSuggestions();
        if (visible.isEmpty()) {
            toast(suggestions.isEmpty() ? "No suggestions to cut" : "The filter hides all of them");
            return;
        }
        List<TimelineView.Clip> chosen = new ArrayList<>();
        for (int index : visible) {
            chosen.add(suggestions.get(index));
        }
        cutList(chosen, "suggestion");
    }
    private double estimateBytes(List<TimelineView.Clip> list) {
        double span = 0;
        for (TimelineView.Clip c : list) {
            span += Math.max(0, c.endS - c.startS);
        }
        double perSecond = durationS > 0 ? source.length() / durationS : 0;
        return span * perSecond;
    }
    private static String mb(double bytes) {
        if (bytes >= 1024.0 * 1024.0 * 1024.0) {
            return String.format(Locale.UK, "%.1f GB", bytes / (1024.0 * 1024.0 * 1024.0));
        }
        return String.format(Locale.UK, "%.0f MB", bytes / (1024.0 * 1024.0));
    }
    /**
     * A name that says where the rally came from and cannot land on an
     * existing file: cutting twice used to overwrite the first lot.
     */
    private File clipFile(File dir, int number, double startS) {
        int at = (int) Math.round(startS);
        String base = String.format(Locale.UK, "rally-%02d-%02dm%02ds", number, at / 60, at % 60);
        File file = new File(dir, base + ".mp4");
        int copy = 2;
        while (file.exists()) {
            file = new File(dir, base + "-" + copy + ".mp4");
            copy++;
        }
        return file;
    }

    private void cutList(List<TimelineView.Clip> toCut, String noun) {
        if (cutting) {
            toast("Still cutting the last lot");
            return;
        }
        if (toCut.isEmpty()) {
            toast("Mark a rally first");
            return;
        }
        File dir = new File(getExternalFilesDir(null), "rallylens");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        double estimate = estimateBytes(toCut);
        long free = dir.getUsableSpace();
        if (estimate > free * 0.9) {
            new AlertDialog.Builder(this)
                    .setTitle("Not enough room")
                    .setMessage("These " + toCut.size() + " " + noun + "s need about " + mb(estimate)
                            + " and the phone has " + mb(free) + " free. Nothing was cut.")
                    .setPositiveButton("OK", null)
                    .show();
            return;
        }
        cutting = true;
        progress.setVisibility(View.VISIBLE);
        progress.setProgress(0);
        cutButton.setEnabled(false);
        clearButton.setEnabled(false);
        saveButton.setEnabled(false);
        cut.clear();
        cutSeconds.clear();
        results.removeAllViews();
        new Thread(() -> {
            for (int i = 0; i < toCut.size(); i++) {
                TimelineView.Clip c = toCut.get(i);
                final int number = i + 1;
                File out = clipFile(dir, number, c.startS);
                try {
                    double seconds = ClipCutter.cut(source, c.startS, c.endS, out, rotationDeg);
                    cut.add(out);
                    cutSeconds.add(seconds);
                } catch (IOException e) {
                    final String message = e.getMessage();
                    ui.post(() -> toast("Clip " + number + " failed: " + message));
                }
                final int pct = (int) (100.0 * (i + 1) / toCut.size());
                ui.post(() -> progress.setProgress(pct));
            }
            ui.post(this::showCut);
        }).start();
    }

    private void showCut() {
        cutting = false;
        progress.setVisibility(View.GONE);
        cutButton.setEnabled(true);
        saveButton.setEnabled(!cut.isEmpty());
        refreshResults();
        double bytes = 0;
        for (File f : cut) {
            bytes += f.length();
        }
        toast(cut.size() + (cut.size() == 1 ? " clip cut · " : " clips cut · ") + mb(bytes));
    }
    /** The suggestions the filter keeps, in the order the sort asks for. */
    private List<Integer> visibleSuggestions() {
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < suggestions.size(); i++) {
            int hits = hitsOf(i);
            if (minHits > 0 && (hits <= 0 || hits < minHits)) {
                continue;
            }
            order.add(i);
        }
        if (sortMode == 1) {
            order.sort((a, b) -> Integer.compare(hitsOf(b), hitsOf(a)));
        } else if (sortMode == 2) {
            order.sort((a, b) -> Double.compare(lengthOf(b), lengthOf(a)));
        }
        return order;
    }

    private int hitsOf(int index) {
        return index < suggestionHits.size() ? suggestionHits.get(index) : 0;
    }

    private double lengthOf(int index) {
        TimelineView.Clip c = suggestions.get(index);
        return c.endS - c.startS;
    }

    private void cycleSort() {
        sortMode = (sortMode + 1) % 3;
        updateSortLabels();
        syncVisible();
    }

    private void cycleFilter() {
        int[] steps = {0, 3, 5, 8, 12};
        int at = 0;
        for (int i = 0; i < steps.length; i++) {
            if (steps[i] == minHits) {
                at = i;
            }
        }
        minHits = steps[(at + 1) % steps.length];
        updateSortLabels();
        syncVisible();
    }

    /** One place that keeps the list, the timeline and the buttons agreeing. */
    private void syncVisible() {
        List<TimelineView.Clip> shown = new ArrayList<>();
        for (int index : visibleSuggestions()) {
            shown.add(suggestions.get(index));
        }
        timeline.setSuggestions(shown);
        updateSuggestButton();
        refreshResults();
    }

    private void updateSortLabels() {
        if (sortButton != null) {
            sortButton.setText(sortMode == 0 ? "Sort: time"
                    : sortMode == 1 ? "Sort: most" : "Sort: longest");
        }
        if (filterButton != null) {
            filterButton.setText(minHits == 0 ? "Hits: any" : "Hits: " + minHits + "+");
        }
    }

    private void updateClipTotal() {
        if (clipTotal == null) {
            return;
        }
        double bytes = 0;
        for (File f : cut) {
            bytes += f.length();
        }
        File dir = new File(getExternalFilesDir(null), "rallylens");
        File[] onDisk = dir.listFiles((d, name) -> name.endsWith(".mp4"));
        int diskCount = onDisk == null ? 0 : onDisk.length;
        long diskBytes = 0;
        if (onDisk != null) {
            for (File f : onDisk) {
                diskBytes += f.length();
            }
        }
        if (cut.isEmpty() && diskCount == 0) {
            clipTotal.setText("");
        } else if (diskCount > cut.size()) {
            clipTotal.setText(cut.size() + " in the list · " + mb(bytes)
                    + " · " + diskCount + " clips in the app, " + mb(diskBytes));
        } else {
            clipTotal.setText(cut.size() + (cut.size() == 1 ? " clip · " : " clips · ") + mb(bytes));
        }
        if (clearButton != null) {
            clearButton.setText(diskCount == 0 ? "Clear clips" : "Clear " + diskCount);
            clearButton.setEnabled(diskCount > 0);
        }
    }

    /** Deletes every cut clip in the app's folder. The recording is never touched. */
    private void clearClips() {
        if (cutting) {
            toast("Still cutting the last lot");
            return;
        }
        File dir = new File(getExternalFilesDir(null), "rallylens");
        File[] onDisk = dir.listFiles((d, name) -> name.endsWith(".mp4"));
        final int count = onDisk == null ? 0 : onDisk.length;
        if (count == 0) {
            toast("No clips to clear");
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Delete all clips?")
                .setMessage("This deletes " + count + " cut clips from the app. "
                        + "The recording itself is not touched.")
                .setNegativeButton("Keep", null)
                .setPositiveButton("Delete", (dialog, which) -> {
                    if (onDisk != null) {
                        for (File f : onDisk) {
                            //noinspection ResultOfMethodCallIgnored
                            f.delete();
                        }
                    }
                    cut.clear();
                    cutSeconds.clear();
                    saveButton.setEnabled(false);
                    refreshResults();
                    toast("Clips cleared");
                })
                .show();
    }

    private void refreshResults() {
        results.removeAllViews();
        List<Integer> visible = visibleSuggestions();
        for (int pos = 0; pos < visible.size(); pos++) {
            final int index = visible.get(pos);
            final TimelineView.Clip c = suggestions.get(index);
            int hits = hitsOf(index);
            // Zero means the count is unknown (picture or body suggestions),
            // not that there were no impacts.
            boolean unknown = hits <= 0;
            // Two hits is a serve and a return at best: worth a look, not trust.
            boolean weak = hits > 0 && hits <= 2;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            TextView label = new TextView(this);
            label.setText("Suggestion " + (index + 1) + "  ·  " + TimelineView.clock(c.endS - c.startS)
                    + "  ·  " + (unknown ? "impacts unknown"
                    : hits + (hits == 1 ? " hit" : " hits")));
            label.setTextColor(weak ? MUTED : TEXT);
            label.setTextSize(13f);
            label.setGravity(Gravity.CENTER_VERTICAL);
            label.setPadding(dp(4), dp(4), dp(4), dp(4));
            label.setOnClickListener(v -> playSpan(c.startS, c.endS));
            Button play = smallButton("Play", () -> playSpan(c.startS, c.endS));
            Button drop = smallButton("Drop", () -> dropSuggestion(index));
            row.setMinimumHeight(dp(40));
            row.addView(label, new LinearLayout.LayoutParams(0, dp(40), 1f));
            row.addView(play, new LinearLayout.LayoutParams(dp(56), dp(32)));
            row.addView(drop, new LinearLayout.LayoutParams(dp(56), dp(32)));
            results.addView(row);
        }
        updateClipTotal();
        for (int i = 0; i < cut.size(); i++) {
            final int index = i;
            final File f = cut.get(i);
            double seconds = i < cutSeconds.size() ? cutSeconds.get(i) : 0;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            TextView label = new TextView(this);
            label.setText("Rally " + (i + 1) + "  ·  " + TimelineView.clock(seconds)
                    + "  ·  " + mb(f.length()));
            label.setTextColor(TEXT);
            label.setTextSize(13f);
            label.setPadding(dp(4), dp(8), dp(4), dp(8));
            label.setOnClickListener(v -> playFile(f));
            Button drop = new Button(this);
            drop.setText("Delete");
            drop.setAllCaps(false);
            drop.setTextSize(12f);
            drop.setTextColor(MUTED);
            drop.setBackground(rounded(CARD, 10));
            drop.setOnClickListener(v -> removeCut(index));
            row.addView(label, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            row.addView(drop, new LinearLayout.LayoutParams(dp(84), dp(38)));
            results.addView(row);
        }
    }
    private void removeCut(int index) {
        if (index < 0 || index >= cut.size()) {
            return;
        }
        File f = cut.remove(index);
        if (index < cutSeconds.size()) {
            cutSeconds.remove(index);
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
        saveButton.setEnabled(!cut.isEmpty());
        refreshResults();
        toast("Clip deleted");
    }

    private Button smallButton(String text, Runnable action) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(11f);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setPadding(0, 0, 0, 0);
        b.setTextColor(MUTED);
        b.setBackground(rounded(CARD, 10));
        b.setOnClickListener(v -> action.run());
        return b;
    }

    /** Plays just this stretch and stops at its end, so a suggestion costs seconds to check. */
    private void playSpan(final double start, final double end) {
        if (player == null) {
            toast("The video is still opening");
            return;
        }
        playing = true;
        playUntil = end;
        playButton.setText("Pause");
        // Seeking is asynchronous: starting before it lands plays from the old position.
        player.setOnSeekCompleteListener(mp -> {
            mp.setOnSeekCompleteListener(null);
            if (playing && playUntil > 0) {
                startPlayer();
                ui.removeCallbacks(followPlayback);
                ui.post(followPlayback);
            }
        });
        seekTo(start);
    }

    private void dropSuggestion(int index) {
        if (index < 0 || index >= suggestions.size()) {
            return;
        }
        suggestions.remove(index);
        if (index < suggestionHits.size()) {
            suggestionHits.remove(index);
        }
        timeline.setSuggestions(suggestions);
        updateSuggestButton();
        refreshResults();
    }

    /** Drops the suggestions with only one or two hits: the ones most likely to be noise. */
    private void dropWeak() {
        for (int i = suggestions.size() - 1; i >= 0; i--) {
            int hits = i < suggestionHits.size() ? suggestionHits.get(i) : 0;
            if (hits > 0 && hits <= 2) {
                suggestions.remove(i);
                if (i < suggestionHits.size()) {
                    suggestionHits.remove(i);
                }
            }
        }
        timeline.setSuggestions(suggestions);
        updateSuggestButton();
        refreshResults();
        toast(suggestions.size() + " suggestions left");
    }

    private void playFile(File f) {
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(Uri.fromFile(f), "video/mp4");
        try {
            startActivity(i);
        } catch (RuntimeException e) {
            toast("No player for that clip");
        }
    }

    private void saveAll() {
        new Thread(() -> {
            int saved = 0;
            for (int i = 0; i < cut.size(); i++) {
                try {
                    GalleryExport.save(this, cut.get(i),
                            String.format(Locale.UK, "RallyLens-%d.mp4", i + 1));
                    saved++;
                } catch (IOException | SecurityException ignored) {
                }
            }
            final int n = saved;
            ui.post(() -> toast(n + " saved to Movies/RallyLens"));
        }).start();
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    /** Fills the screen with data for a render test; no video decoding involved. */
    void fillForTest(float[] loudnessDb, List<Double> hits, double duration,
                     List<TimelineView.Clip> marked, List<TimelineView.Clip> suggested) {
        durationS = duration;
        hitTimes = hits;
        timeline.setData(loudnessDb, hits, duration);
        timeline.setSuggestions(suggested);
        suggestions.clear();
        suggestions.addAll(suggested);
        suggestionHits.clear();
        for (int i = 0; i < suggested.size(); i++) {
            suggestionHits.add(0);
        }
        updateSuggestButton();
        refreshResults();
        clips.clear();
        clips.addAll(marked);
        timeline.setClips(clips);
        timeline.select(clips.isEmpty() ? -1 : 0);
        currentPlayhead = duration * 0.34;
        timeline.setPlayhead(currentPlayhead);
        updateSummary();
        updateInOut();
        status.setText("3 suggestions in grey. Tap the timeline, then Rally start and Rally end.");
    }

    @Override
    protected void onDestroy() {
        releasePlayer();
        super.onDestroy();
    }

    protected void onStop() {
        // Nothing should keep ticking once the screen is gone.
        playing = false;
        ui.removeCallbacks(followPlayback);
        pausePlayer();
        super.onStop();
    }

    // --------------------------------------------------------------- timeline

    @Override
    public void onSeek(double seconds) {
        currentPlayhead = seconds;
        timeline.setPlayhead(currentPlayhead);
        seekPlayerMs((int) (seconds * 1000));
        updateInOut();
    }

    @Override
    public void onClipChanged(int index) {
        if (index >= 0 && index < clips.size()) {
            TimelineView.Clip c = clips.get(index);
            timeline.setPlayhead(c.startS);
        }
        updateSummary();
    }
}
