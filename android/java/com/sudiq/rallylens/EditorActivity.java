package com.sudiq.rallylens;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaMetadataRetriever;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.Window;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.RadioButton;
import android.widget.RadioGroup;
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
    private TextView titleView;
    private TextView durationBadge;
    private TextView playOverlay;
    private File stateFile;
    private volatile boolean prepared;
    /** Row stills stay off until the decoder contention question is settled. */
    private static final boolean ROW_STILLS = false;
    private TextView chipFilter;
    private TextView chipSort;
    private TextView chipClips;
    private Button exportButton;
    private LinearLayout morePanel;
    private int minLengthS = 0;
    private File lastExport;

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
        if (source != null) {
            stateFile = SessionState.fileFor(
                    new File(getExternalFilesDir(null), "rallylens"), source);
        }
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
        root.setPadding(dp(14), dp(10), dp(14), dp(8));

        // ---- header: back, which session, and the rest of the tools
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView back = new TextView(this);
        back.setText("\u2039");
        back.setTextSize(28f);
        back.setTextColor(TEXT);
        back.setPadding(dp(4), 0, dp(12), 0);
        back.setOnClickListener(v -> finish());
        header.addView(back);
        titleView = new TextView(this);
        titleView.setText(sessionTitle());
        titleView.setTextSize(18f);
        titleView.setTypeface(titleView.getTypeface(), android.graphics.Typeface.BOLD);
        titleView.setTextColor(TEXT);
        header.addView(titleView, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView more = new TextView(this);
        more.setText("\u00b7\u00b7\u00b7");
        more.setTextSize(22f);
        more.setTextColor(MUTED);
        more.setPadding(dp(14), 0, dp(2), 0);
        more.setOnClickListener(v -> showMore());
        header.addView(more);
        root.addView(header);

        // ---- the picture, with its own controls sitting on top of it
        FrameLayout videoHolder = new FrameLayout(this);
        videoHolder.setBackgroundColor(Color.BLACK);
        video = new TextureView(this);
        // Centre the picture in its box: a portrait clip pinned to the top left
        // of a wide holder is what "the video looks weird" was.
        FrameLayout.LayoutParams videoParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        videoParams.gravity = Gravity.CENTER;
        videoHolder.addView(video, videoParams);

        playOverlay = new TextView(this);
        playOverlay.setText("\u25b6");
        playOverlay.setTextSize(30f);
        playOverlay.setTextColor(Color.WHITE);
        playOverlay.setBackground(rounded(0x8C000000, 34));
        playOverlay.setGravity(Gravity.CENTER);
        playOverlay.setClickable(false);
        FrameLayout.LayoutParams overlayParams = new FrameLayout.LayoutParams(dp(68), dp(68));
        overlayParams.gravity = Gravity.CENTER;
        videoHolder.addView(playOverlay, overlayParams);
        videoHolder.setOnClickListener(v -> togglePlay());

        durationBadge = new TextView(this);
        durationBadge.setTextSize(11f);
        durationBadge.setTextColor(TEXT);
        durationBadge.setBackground(rounded(0x99000000, 6));
        durationBadge.setPadding(dp(7), dp(2), dp(7), dp(2));
        FrameLayout.LayoutParams badgeParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        badgeParams.gravity = Gravity.BOTTOM | Gravity.START;
        badgeParams.setMargins(dp(10), 0, 0, dp(10));
        videoHolder.addView(durationBadge, badgeParams);

        rotateButton = new Button(this);
        rotateButton.setText("\u27f3");
        rotateButton.setTextSize(15f);
        rotateButton.setAllCaps(false);
        rotateButton.setTextColor(TEXT);
        rotateButton.setBackground(rounded(0x99000000, 20));
        rotateButton.setMinWidth(0);
        rotateButton.setMinHeight(0);
        rotateButton.setMinimumWidth(0);
        rotateButton.setMinimumHeight(0);
        rotateButton.setPadding(0, 0, 0, 0);
        rotateButton.setGravity(Gravity.CENTER);
        rotateButton.setOnClickListener(v -> rotatePicture());
        FrameLayout.LayoutParams rotParams = new FrameLayout.LayoutParams(dp(40), dp(40));
        rotParams.gravity = Gravity.TOP | Gravity.END;
        rotParams.setMargins(0, dp(12), dp(12), 0);
        videoHolder.addView(rotateButton, rotParams);

        root.addView(videoHolder, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 2.1f));

        timeline = new TimelineView(this);
        timeline.setListener(this);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(72));
        tl.topMargin = dp(8);
        root.addView(timeline, tl);

        // ---- one line that says what the list is showing
        HorizontalScrollView chipScroll = new HorizontalScrollView(this);
        chipScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout chipRow = new LinearLayout(this);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        chipRow.setPadding(0, dp(10), 0, 0);
        chipFilter = pill("All points", this::showFilterSheet);
        chipSort = pill("Recording order", this::showFilterSheet);
        chipClips = pill("No clips yet", this::showMore);
        chipRow.addView(chipFilter);
        chipRow.addView(chipSort);
        chipRow.addView(chipClips);
        chipScroll.addView(chipRow);
        root.addView(chipScroll);

        summary = new TextView(this);
        summary.setTextSize(13f);
        summary.setTextColor(TEXT);
        summary.setPadding(dp(2), dp(10), 0, dp(2));
        root.addView(summary);

        status = new TextView(this);
        status.setTextSize(12f);
        status.setTextColor(MUTED);
        status.setOnClickListener(v -> skipAnalysis());
        status.setPadding(dp(2), dp(2), 0, dp(4));
        root.addView(status);

        inOut = new TextView(this);
        inOut.setTextSize(11f);
        inOut.setTextColor(MUTED);
        inOut.setPadding(dp(2), 0, 0, dp(2));
        root.addView(inOut);

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        progress.setVisibility(View.GONE);
        root.addView(progress, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(5)));

        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        results = new LinearLayout(this);
        results.setOrientation(LinearLayout.VERTICAL);
        results.setPadding(0, dp(4), 0, dp(16));
        scroll.addView(results);
        // The list shares the leftover height with the picture, so neither is
        // ever pushed off the bottom of the screen; it scrolls when long.
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 2.4f));

        // ---- the two things he actually does
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setPadding(0, dp(6), 0, 0);
        exportButton = button("Export", this::showExportSheet, 2f, ACCENT, Color.BLACK);
        exportButton.setTextSize(12f);
        saveButton = button("Save clips", this::saveAll, 1.1f, CARD, ACCENT);
        saveButton.setEnabled(false);
        bar.addView(exportButton);
        bar.addView(saveButton);
        root.addView(bar);

        // ---- everything that used to be a row of buttons, off the main screen
        morePanel = new LinearLayout(this);
        morePanel.setOrientation(LinearLayout.VERTICAL);
        morePanel.setPadding(dp(4), dp(4), dp(4), dp(4));

        TextView hint = new TextView(this);
        hint.setText("Tap the timeline to scrub. Rally start and Rally end mark a rally by hand. "
                + "The yellow ticks are likely hits.");
        hint.setTextSize(12f);
        hint.setTextColor(MUTED);
        hint.setPadding(0, 0, 0, dp(8));
        morePanel.addView(hint);

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.addView(button("\u25c0 hit", () -> jumpHit(-1), 0.8f, CARD, TEXT));
        playButton = button("Play", this::togglePlay, 1f, CARD, TEXT);
        row1.addView(playButton);
        row1.addView(button("hit \u25b6", () -> jumpHit(1), 0.8f, CARD, TEXT));
        morePanel.addView(row1);

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setPadding(0, dp(6), 0, 0);
        row2.addView(button("Rally start", this::setIn, 1f, CARD, TEXT));
        row2.addView(button("Rally end", this::setOut, 1f, CARD, TEXT));
        row2.addView(button("Delete rally", this::deleteSelected, 1f, CARD, MUTED));
        morePanel.addView(row2);

        LinearLayout row3 = new LinearLayout(this);
        row3.setOrientation(LinearLayout.HORIZONTAL);
        row3.setPadding(0, dp(6), 0, 0);
        cutButton = button("Cut marked rally", this::cutAll, 1.6f, CARD, ACCENT);
        suggestButton = button("Cut all suggestions", this::cutSuggestions, 1.4f, CARD, ACCENT);
        suggestButton.setTextSize(12f);
        suggestButton.setEnabled(false);
        row3.addView(cutButton);
        row3.addView(suggestButton);
        morePanel.addView(row3);

        LinearLayout row4 = new LinearLayout(this);
        row4.setOrientation(LinearLayout.HORIZONTAL);
        row4.setPadding(0, dp(6), 0, 0);
        dropWeakButton = button("Drop weak", this::dropWeak, 1f, CARD, MUTED);
        dropWeakButton.setTextSize(12f);
        dropWeakButton.setEnabled(false);
        clearButton = button("Clear clips", this::clearClips, 1f, CARD, MUTED);
        clearButton.setTextSize(12f);
        clearButton.setEnabled(false);
        row4.addView(dropWeakButton);
        row4.addView(clearButton);
        morePanel.addView(row4);

        clipTotal = new TextView(this);
        clipTotal.setTextSize(12f);
        clipTotal.setTextColor(MUTED);
        clipTotal.setPadding(0, dp(8), 0, 0);
        morePanel.addView(clipTotal);


        pictureButton = new Button(this);
        pictureButton.setText("Suggest from picture");
        pictureButton.setAllCaps(false);
        pictureButton.setTextSize(12f);
        pictureButton.setTextColor(TEXT);
        pictureButton.setBackground(rounded(CARD, 10));
        pictureButton.setOnClickListener(v -> suggestFromPicture());
        morePanel.addView(pictureButton);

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
        morePanel.addView(poseSwitch);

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
        prepared = false;
        try {
            player = new MediaPlayer();
            player.setSurface(surface);
            player.setDataSource(source.getAbsolutePath());
            player.setOnPreparedListener(mp -> {
                // The player's own answer is wrong often enough on long files (a
                // 30 minute recording came back as one second) that the file's
                // metadata gets the final say.
                prepared = true;
                durationS = resolveDuration(mp.getDuration() / 1000.0, source);
                applyVideoRotation(rotationOf(source) + userRotation);
                if (durationS <= 0.5) {
                    status.setText("Could not read this video's length. If it was just recorded, "
                            + "give it a moment and open it again.");
                }
                timeline.setPlayhead(0);
                updateInOut();
                updateSummary();
                if (!restoreReview()) {
                    loadAnalysis();
                }
            });
            player.setOnErrorListener((mp, what, extra) -> {
                prepared = false;
                final String message = "The player could not open this video ("
                        + what + "/" + extra + ")";
                status.setText(message);
                toast(message);
                return true;
            });
            player.setOnCompletionListener(mp -> {
                playing = false;
                ui.removeCallbacks(followPlayback);
                playButton.setText("Play");
                if (playOverlay != null) {
                    playOverlay.setText("\u25b6");
                    playOverlay.setVisibility(View.VISIBLE);
                }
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
                            // Half open, so an impact on the edge belongs to one span.
                            if (hit >= rally.startS && hit < rally.endS) {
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
                        saveReview(true);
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
        if (player == null || !prepared) {
            toast("The video is still opening");
            return;
        }
        if (playing) {
            pausePlayer();
            playing = false;
            ui.removeCallbacks(followPlayback);
            playButton.setText("Play");
            if (playOverlay != null) {
                playOverlay.setText("\u25b6");
                playOverlay.setVisibility(View.VISIBLE);
            }
        } else {
            playUntil = -1;
            seekTo(currentPlayhead);
            startPlayer();
            playing = true;
            playButton.setText("Pause");
            if (playOverlay != null) {
                playOverlay.setText("\u2016");
                playOverlay.setVisibility(View.GONE);
            }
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
        saveReview(true);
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
            if (minLengthS > 0 && lengthOf(i) < minLengthS) {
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
        updateChips();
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
                    if (cutting) {
                        toast("A cut is running, try again when it finishes");
                        return;
                    }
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

private TextView pill(String label, Runnable action) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(11f);
        t.setTextColor(TEXT);
        t.setBackground(rounded(0xFF1E262D, 16));
        t.setPadding(dp(12), dp(7), dp(12), dp(7));
        t.setGravity(Gravity.CENTER);
        t.setOnClickListener(v -> action.run());
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.rightMargin = dp(8);
        t.setLayoutParams(p);
        return t;
    }

private String sessionTitle() {
        if (source == null) {
            return "Session";
        }
        String name = source.getName();
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("PXL_(\\d{4})(\\d{2})(\\d{2})_(\\d{2})(\\d{2})").matcher(name);
        if (m.find()) {
            String[] months = {"Jan", "Feb", "Mar", "Apr", "May", "Jun",
                    "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"};
            int month = Integer.parseInt(m.group(2));
            if (month >= 1 && month <= 12) {
                return Integer.parseInt(m.group(3)) + " " + months[month - 1]
                        + "  \u00b7  " + m.group(4) + ":" + m.group(5);
            }
        }
        java.util.regex.Matcher imported = java.util.regex.Pattern
                .compile("import-(\\d{4})(\\d{2})(\\d{2})-(\\d{2})(\\d{2})").matcher(name);
        if (imported.find()) {
            String[] months = {"Jan", "Feb", "Mar", "Apr", "May", "Jun",
                    "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"};
            int month = Integer.parseInt(imported.group(2));
            if (month >= 1 && month <= 12) {
                return "Imported  " + Integer.parseInt(imported.group(3)) + " "
                        + months[month - 1] + "  \u00b7  "
                        + imported.group(4) + ":" + imported.group(5);
            }
        }
        return name.endsWith(".mp4") ? name.substring(0, name.length() - 4) : name;
    }

private void updateChips() {
        if (chipFilter == null) {
            return;
        }
        int n = visibleSuggestions().size();
        String length = minLengthS == 0 ? "" : "  \u00b7  " + minLengthS + "s+";
        if (minHits == 0 && minLengthS == 0) {
            chipFilter.setText("All points");
        } else {
            chipFilter.setText((minHits == 0 ? "Any impacts" : minHits + "+ impacts") + length);
        }
        chipSort.setText(sortMode == 0 ? "Recording order"
                : sortMode == 1 ? "Most hits" : "Longest");
        double bytes = 0;
        for (File f : cut) {
            bytes += f.length();
        }
        chipClips.setText(cut.isEmpty() ? "No clips yet"
                : cut.size() + (cut.size() == 1 ? " clip  \u00b7  " : " clips  \u00b7  ") + mb(bytes));
        if (exportButton != null) {
            exportButton.setText(n == 0 ? "Nothing matches"
                    : "Export " + n + " suggested points");
            exportButton.setEnabled(n > 0 && !cutting);
        }
        double shownSeconds = 0;
        for (int index : visibleSuggestions()) {
            shownSeconds += lengthOf(index);
        }
        if (summary != null) {
            summary.setText(n + (n == 1 ? " suggested point" : " suggested points")
                    + "  \u00b7  " + TimelineView.clock(shownSeconds) + " of tennis");
        }
        if (durationBadge != null && durationS > 0) {
            durationBadge.setText(TimelineView.clock(durationS));
        }
    }

    private boolean restoreReview() {
        SessionState.Saved saved = SessionState.load(stateFile, source);
        if (!saved.usable()) {
            return false;
        }
        suggestions.clear();
        suggestionHits.clear();
        for (int i = 0; i < saved.spans.size(); i++) {
            double[] span = saved.spans.get(i);
            suggestions.add(new TimelineView.Clip(span[0], span[1]));
            suggestionHits.add(saved.hits.get(i));
        }
        minHits = saved.minHits;
        minLengthS = saved.minLengthS;
        sortMode = saved.sortMode;
        userRotation = saved.rotation;
        cut.clear();
        cutSeconds.clear();
        File dir = new File(getExternalFilesDir(null), "rallylens");
        for (String name : saved.clips) {
            File clip = new File(dir, name);
            if (clip.exists()) {
                cut.add(clip);
                cutSeconds.add(0.0);
            }
        }
        // The timeline defaults to one second until it is told the length.
        float[] trace = new float[saved.trace.size() * 10];
        for (int i = 0; i < saved.trace.size(); i++) {
            float v = saved.trace.get(i);
            for (int k = 0; k < 10; k++) {
                int at = i * 10 + k;
                if (at < trace.length) {
                    trace[at] = v;
                }
            }
        }
        hitTimes = new ArrayList<>(saved.hitTimes);
        timeline.setData(trace, hitTimes, durationS);
        updateSortLabels();
        syncVisible();
        saveButton.setEnabled(!cut.isEmpty());
        if (saved.playhead > 0) {
            currentPlayhead = saved.playhead;
            timeline.setPlayhead(currentPlayhead);
            seekPlayerMs((int) (saved.playhead * 1000));
            updateInOut();
        }
        status.setText("Picked up where you stopped: " + suggestions.size()
                + " suggested points" + (visibleSuggestions().size() == suggestions.size()
                ? "" : " (" + visibleSuggestions().size() + " shown)")
                + ", " + cut.size() + (cut.size() == 1 ? " clip" : " clips") + ".");
        return true;
    }

    private void saveReview(boolean analysed) {
        SessionState.save(stateFile, source, suggestions, suggestionHits,
                minHits, minLengthS, sortMode, cut, currentPlayhead, userRotation, analysed,
                hitTimes, loudness);
    }

private void showMore() {
        if (morePanel == null) {
            return;
        }
        if (morePanel.getParent() instanceof ViewGroup) {
            ((ViewGroup) morePanel.getParent()).removeView(morePanel);
        }
        new AlertDialog.Builder(this)
                .setTitle("More")
                .setView(morePanel)
                .setNegativeButton("Close", null)
                .show();
    }

private void showFilterSheet() {
        final int[] length = {minLengthS};
        final int[] hits = {minHits};
        final int[] sort = {sortMode};

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);

        TextView count = new TextView(this);
        count.setTextSize(13f);
        count.setTextColor(MUTED);

        final Button apply = new Button(this);
        apply.setAllCaps(false);
        apply.setTextSize(15f);
        apply.setTextColor(Color.BLACK);
        apply.setBackground(rounded(ACCENT, 14));

        Runnable refresh = () -> {
            int n = 0;
            double seconds = 0;
            for (int i = 0; i < suggestions.size(); i++) {
                int h = hitsOf(i);
                if (hits[0] > 0 && (h <= 0 || h < hits[0])) {
                    continue;
                }
                if (length[0] > 0 && lengthOf(i) < length[0]) {
                    continue;
                }
                n++;
                seconds += lengthOf(i);
            }
            count.setText(n + " of " + suggestions.size() + " suggested points  \u00b7  "
                    + TimelineView.clock(seconds) + " of tennis");
            apply.setText(n == 0 ? "Nothing matches" : "Show " + n
                    + (n == 1 ? " point" : " points"));
            apply.setEnabled(n > 0);
        };

        box.addView(filterGroup("LENGTH", new String[]{"Any", "5s+", "10s+", "20s+"},
                new int[]{0, 5, 10, 20}, length, refresh));
        box.addView(filterGroup("HITS", new String[]{"Any", "3+", "5+", "8+", "12+"},
                new int[]{0, 3, 5, 8, 12}, hits, refresh));
        box.addView(filterGroup("SORT", new String[]{"Recording order", "Longest", "Most hits"},
                new int[]{0, 2, 1}, sort, refresh));
        count.setPadding(0, dp(14), 0, 0);
        box.addView(count);

        LinearLayout footer = new LinearLayout(this);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        Button reset = new Button(this);
        reset.setText("Reset");
        reset.setAllCaps(false);
        reset.setTextSize(14f);
        reset.setTextColor(TEXT);
        reset.setBackground(rounded(0xFF20272E, 14));
        reset.setOnClickListener(v -> {
            length[0] = 0;
            hits[0] = 0;
            sort[0] = 0;
            for (int k = 0; k < box.getChildCount(); k++) {
                View child = box.getChildAt(k);
                if (child instanceof LinearLayout) {
                    relabelGroups((LinearLayout) child, length, hits, sort);
                }
            }
            refresh.run();
        });
        footer.addView(reset, new LinearLayout.LayoutParams(0, dp(48), 1f));
        LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(0, dp(48), 2.2f);
        ap.leftMargin = dp(8);
        footer.addView(apply, ap);

        apply.setOnClickListener(v -> {
            minLengthS = length[0];
            minHits = hits[0];
            sortMode = sort[0];
            updateSortLabels();
            syncVisible();
            saveReview(true);
        });

        refresh.run();
        bottomSheet("Filter points", box, footer);
    }

private void bottomSheet(String title, View body, View footer) {
        Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(CARD);
        float r = dp(20);
        bg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        box.setBackground(bg);
        box.setPadding(dp(16), dp(14), dp(16), dp(16));

        TextView head = new TextView(this);
        head.setText(title);
        head.setTextSize(20f);
        head.setTypeface(head.getTypeface(), android.graphics.Typeface.BOLD);
        head.setTextColor(TEXT);
        box.addView(head);
        box.addView(body, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        if (footer != null) {
            LinearLayout.LayoutParams fp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            fp.topMargin = dp(14);
            box.addView(footer, fp);
        }

        dialog.setContentView(box);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(0x00000000));
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            window.setGravity(Gravity.BOTTOM);
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            WindowManager.LayoutParams lp = window.getAttributes();
            lp.dimAmount = 0.6f;
            window.setAttributes(lp);
        }
        dialog.show();
    }

private View filterGroup(String label, String[] labels, final int[] values,
                             final int[] selected, final Runnable refresh) {
        LinearLayout group = new LinearLayout(this);
        group.setOrientation(LinearLayout.VERTICAL);
        group.setPadding(0, dp(12), 0, 0);
        TextView head = new TextView(this);
        head.setText(label);
        head.setTextSize(10f);
        head.setTextColor(MUTED);
        head.setLetterSpacing(0.14f);
        group.addView(head);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(6), 0, 0);
        final TextView[] chips = new TextView[labels.length];
        for (int i = 0; i < labels.length; i++) {
            final int at = i;
            chips[i] = pill(labels[i], () -> {
                selected[0] = values[at];
                for (int k = 0; k < chips.length; k++) {
                    boolean on = k == at;
                    chips[k].setBackground(rounded(on ? ACCENT : 0xFF1E262D, 16));
                    chips[k].setTextColor(on ? Color.BLACK : TEXT);
                }
                refresh.run();
            });
            if (values[i] == selected[0]) {
                chips[i].setBackground(rounded(ACCENT, 16));
                chips[i].setTextColor(Color.BLACK);
            }
            row.addView(chips[i]);
        }
        group.addView(row);
        return group;
    }

private void relabelGroups(LinearLayout group, int[] length, int[] hits, int[] sort) {
        if (group.getChildCount() < 2) {
            return;
        }
        View rowView = group.getChildAt(1);
        if (!(rowView instanceof LinearLayout)) {
            return;
        }
        LinearLayout row = (LinearLayout) rowView;
        TextView head = group.getChildAt(0) instanceof TextView ? (TextView) group.getChildAt(0) : null;
        String label = head == null ? "" : head.getText().toString();
        int[] values = label.equals("LENGTH") ? new int[]{0, 5, 10, 20}
                : label.equals("HITS") ? new int[]{0, 3, 5, 8, 12}
                : new int[]{0, 2, 1};
        int selected = label.equals("LENGTH") ? length[0]
                : label.equals("HITS") ? hits[0] : sort[0];
        for (int i = 0; i < row.getChildCount() && i < values.length; i++) {
            boolean on = values[i] == selected;
            View chip = row.getChildAt(i);
            chip.setBackground(rounded(on ? ACCENT : 0xFF1E262D, 16));
            if (chip instanceof TextView) {
                ((TextView) chip).setTextColor(on ? Color.BLACK : TEXT);
            }
        }
    }

private void showExportSheet() {
        final List<Integer> visible = visibleSuggestions();
        if (visible.isEmpty()) {
            toast("Nothing matches the filter");
            return;
        }
        double seconds = 0;
        for (int index : visible) {
            seconds += lengthOf(index);
        }
        long estimate = seconds > 0 && durationS > 0 && source != null
                ? (long) (source.length() * (seconds / durationS)) : 0;

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);

        TextView head = new TextView(this);
        head.setText(visible.size() + (visible.size() == 1 ? " suggested point" : " suggested points")
                + "  \u00b7  " + TimelineView.clock(seconds) + " of tennis"
                + (estimate > 1_000_000 ? "  \u00b7  about " + mb(estimate) : ""));
        head.setTextSize(13f);
        head.setTextColor(MUTED);
        head.setPadding(0, dp(6), 0, dp(4));
        box.addView(head);

        RadioGroup group = new RadioGroup(this);
        group.setOrientation(RadioGroup.VERTICAL);
        group.setPadding(0, dp(6), 0, 0);
        final RadioButton joined = new RadioButton(this);
        joined.setText("One video, joined");
        joined.setTextSize(15f);
        joined.setTextColor(TEXT);
        joined.setId(1);
        joined.setChecked(true);
        final RadioButton separate = new RadioButton(this);
        separate.setText("Separate clips");
        separate.setTextSize(15f);
        separate.setTextColor(TEXT);
        separate.setId(2);
        group.addView(joined);
        group.addView(separate);
        box.addView(group);

        TextView note = new TextView(this);
        note.setText("Joined copies the picture exactly as it was recorded, with no re-encode. "
                + "Separate clips land in Movies/RallyLens.");
        note.setTextSize(11f);
        note.setTextColor(MUTED);
        note.setPadding(0, dp(6), 0, 0);
        box.addView(note);

        Button go = new Button(this);
        go.setText("Export " + visible.size()
                + (visible.size() == 1 ? " suggested point" : " suggested points"));
        go.setAllCaps(false);
        go.setTextSize(15f);
        go.setTextColor(Color.BLACK);
        go.setBackground(rounded(ACCENT, 14));
        go.setOnClickListener(v -> {
            if (separate.isChecked()) {
                cutSuggestions();
            } else {
                exportJoined(visible);
            }
        });

        bottomSheet("Export", box, go);
    }

private void exportJoined(List<Integer> order) {
        if (cutting) {
            toast("Still working on the last one");
            return;
        }
        final List<double[]> spans = new ArrayList<>();
        for (int index : order) {
            TimelineView.Clip c = suggestions.get(index);
            spans.add(new double[]{c.startS, c.endS});
        }
        File dir = new File(getCacheDir(), "exports");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        final File dest = new File(dir, "RallyLens-" + System.currentTimeMillis() + ".mp4");
        cutting = true;
        progress.setVisibility(View.VISIBLE);
        progress.setProgress(0);
        if (exportButton != null) {
            exportButton.setEnabled(false);
        }
        status.setText("Joining " + spans.size() + " points into one video\u2026");
        new Thread(() -> {
            String failure = null;
            double seconds = 0;
            try {
                seconds = ExportJoin.join(source, spans, dest, rotationDeg,
                        pct -> ui.post(() -> progress.setProgress(pct)));
            } catch (IOException | RuntimeException e) {
                failure = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            }
            final String problem = failure;
            final double length = seconds;
            ui.post(() -> {
                cutting = false;
                progress.setVisibility(View.GONE);
                updateChips();
                if (problem != null) {
                    status.setText("Export failed: " + problem);
                    toast("Export failed: " + problem);
                    return;
                }
                lastExport = dest;
                status.setText("Joined " + spans.size() + " points  \u00b7  "
                        + TimelineView.clock(length) + "  \u00b7  " + mb(dest.length()));
                shareExport(dest);
            });
        }).start();
    }

private void shareExport(File file) {
        try {
            Uri uri = GalleryExport.save(this, file,
                    "RallyLens-" + System.currentTimeMillis() + ".mp4");
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("video/mp4");
            send.putExtra(Intent.EXTRA_STREAM, uri);
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(send, "Share the export"));
        } catch (IOException | RuntimeException e) {
            toast("Saved in the app, but could not share it: " + e.getMessage());
        }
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
            row.setPadding(0, dp(5), 0, dp(5));

            ImageView thumb = new ImageView(this);
            thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
            thumb.setBackground(rounded(CARD, 8));
            row.addView(thumb, new LinearLayout.LayoutParams(dp(44), dp(44)));
            if (ROW_STILLS) {
                Thumbs.load(source, c.startS, thumb, dp(44));
            }

            LinearLayout text = new LinearLayout(this);
            text.setOrientation(LinearLayout.VERTICAL);
            text.setPadding(dp(10), 0, dp(6), 0);
            TextView label = new TextView(this);
            label.setText("Point " + (index + 1) + "  \u00b7  "
                    + TimelineView.clock(c.endS - c.startS));
            label.setTextColor(weak ? MUTED : TEXT);
            label.setTextSize(14f);
            label.setTypeface(label.getTypeface(), android.graphics.Typeface.BOLD);
            TextView sub = new TextView(this);
            sub.setText(TimelineView.clock(c.startS) + "  \u00b7  "
                    + (unknown ? "impacts unknown"
                    : hits + (hits == 1 ? " estimated impact" : " estimated impacts")));
            sub.setTextColor(MUTED);
            sub.setTextSize(11f);
            text.addView(label);
            text.addView(sub);
            row.addView(text, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            row.setOnClickListener(v -> playSpan(c.startS, c.endS));

            TextView play = pill("\u25b6", () -> playSpan(c.startS, c.endS));
            play.setTextColor(Color.BLACK);
            play.setBackground(rounded(ACCENT, 21));
            play.setTextSize(12f);
            row.addView(play, new LinearLayout.LayoutParams(dp(40), dp(40)));
            TextView drop = pill("\u2715", () -> dropSuggestion(index));
            drop.setTextColor(MUTED);
            row.addView(drop, new LinearLayout.LayoutParams(dp(32), dp(32)));

            results.addView(row);
        }
        updateClipTotal();
        updateChips();
        for (int i = 0; i < cut.size(); i++) {
            final int index = i;
            final File f = cut.get(i);
            double seconds = i < cutSeconds.size() ? cutSeconds.get(i) : 0;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            TextView label = new TextView(this);
            label.setText("Clip " + (i + 1) + "  \u00b7  " + TimelineView.clock(seconds)
                    + "  \u00b7  " + mb(f.length()));
            label.setTextColor(TEXT);
            label.setTextSize(13f);
            label.setPadding(dp(4), dp(8), dp(4), dp(8));
            label.setOnClickListener(v -> playFile(f));
            TextView drop = pill("\u2715", () -> removeCut(index));
            drop.setTextColor(MUTED);
            row.addView(label, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            row.addView(drop, new LinearLayout.LayoutParams(dp(32), dp(32)));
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
        if (player == null || !prepared) {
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
                if (playOverlay != null) {
                    playOverlay.setVisibility(View.GONE);
                }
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
        syncVisible();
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
        syncVisible();
        saveReview(true);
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
        saveReview(!suggestions.isEmpty());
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
