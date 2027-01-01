package com.sudiq.rallylens;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * What the app remembers about one recording: the suggestions it found, which
 * of them he dropped, the filter he was using, the clips already cut and where
 * the playhead was. Keyed to the file's name, size and modification time, so a
 * different recording with a recycled name cannot inherit this one's review.
 */
final class SessionState {

    static final class Saved {
        final List<double[]> spans = new ArrayList<>();
        final List<Integer> hits = new ArrayList<>();
        final List<String> clips = new ArrayList<>();
        /** Impact times in seconds: the timeline's ticks and the seek targets. */
        final List<Double> hitTimes = new ArrayList<>();
        /** The sound trace at 1 Hz, enough to draw the strip without a re-read. */
        final List<Float> trace = new ArrayList<>();
        int minHits;
        int minLengthS;
        int sortMode;
        int rotation;
        double playhead;
        /** Analysis finished. Rejecting every suggestion does not undo that. */
        boolean analysed;
        /** Rallies he marked by hand, which are his work, not a suggestion. */
        final List<double[]> manual = new ArrayList<>();
        double pendingStart = -1;
        /** Each cut's real length, so a restored list does not read 00:00. */
        final List<Double> clipSeconds = new ArrayList<>();

        boolean usable() {
            return analysed;
        }
    }

    private SessionState() {
    }

    /** One file per recording, under the app's own folder. */
    static File fileFor(File dir, File source) {
        String name = source.getName();
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            name = name.substring(0, dot);
        }
        return new File(new File(dir, "state"), name + ".json");
    }

    static Saved load(File file, File source) {
        Saved saved = new Saved();
        if (file == null || !file.exists() || source == null) {
            return saved;
        }
        try (FileInputStream in = new FileInputStream(file);
             InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            StringBuilder text = new StringBuilder();
            char[] buf = new char[4096];
            int n;
            while ((n = reader.read(buf)) > 0) {
                text.append(buf, 0, n);
            }
            JSONObject root = new JSONObject(text.toString());
            // A different file wearing the same name must not inherit a review.
            if (root.optLong("size") != source.length()
                    || root.optLong("mtime") != source.lastModified()) {
                return saved;
            }
            JSONArray spans = root.optJSONArray("spans");
            JSONArray hits = root.optJSONArray("hits");
            if (spans != null) {
                for (int i = 0; i < spans.length(); i++) {
                    JSONArray pair = spans.optJSONArray(i);
                    if (pair == null || pair.length() < 2) {
                        continue;
                    }
                    saved.spans.add(new double[]{pair.getDouble(0), pair.getDouble(1)});
                    saved.hits.add(hits != null && i < hits.length() ? hits.optInt(i) : 0);
                }
            }
            JSONArray clips = root.optJSONArray("clips");
            if (clips != null) {
                for (int i = 0; i < clips.length(); i++) {
                    saved.clips.add(clips.optString(i));
                }
            }
            JSONArray hitTimes = root.optJSONArray("hitTimes");
            if (hitTimes != null) {
                for (int i = 0; i < hitTimes.length(); i++) {
                    saved.hitTimes.add(hitTimes.optDouble(i, 0));
                }
            }
            JSONArray trace = root.optJSONArray("trace");
            if (trace != null) {
                for (int i = 0; i < trace.length(); i++) {
                    saved.trace.add((float) trace.optDouble(i, -60));
                }
            }
            saved.minHits = root.optInt("minHits", 0);
            saved.minLengthS = root.optInt("minLength", 0);
            saved.sortMode = root.optInt("sort", 0);
            saved.rotation = root.optInt("rotation", 0);
            saved.playhead = root.optDouble("playhead", 0);
            saved.analysed = root.optBoolean("analysed", false);
            JSONArray manual = root.optJSONArray("manual");
            if (manual != null) {
                for (int i = 0; i < manual.length(); i++) {
                    JSONArray pair = manual.optJSONArray(i);
                    if (pair != null && pair.length() >= 2) {
                        saved.manual.add(new double[]{pair.getDouble(0), pair.getDouble(1)});
                    }
                }
            }
            saved.pendingStart = root.optDouble("pendingStart", -1);
            JSONArray seconds = root.optJSONArray("clipSeconds");
            if (seconds != null) {
                for (int i = 0; i < seconds.length(); i++) {
                    saved.clipSeconds.add(seconds.optDouble(i, 0));
                }
            }
            return saved;
        } catch (IOException | JSONException | RuntimeException e) {
            // A state file that will not parse is worth less than the video:
            // start fresh rather than refuse to open the session.
            return new Saved();
        }
    }

    /** The plain save, for a review with no hand marks and no clip lengths. */
    static void save(File file, File source, List<TimelineView.Clip> suggestions,
                     List<Integer> hits, int minHits, int minLengthS, int sortMode,
                     List<File> clips, double playhead, int rotation, boolean analysed,
                     List<Double> hitTimes, float[] loudnessDb) {
        save(file, source, suggestions, hits, minHits, minLengthS, sortMode, clips, playhead,
                rotation, analysed, hitTimes, loudnessDb, null, -1, null);
    }

    static void save(File file, File source, List<TimelineView.Clip> suggestions,
                     List<Integer> hits, int minHits, int minLengthS, int sortMode,
                     List<File> clips, double playhead, int rotation, boolean analysed,
                     List<Double> hitTimes, float[] loudnessDb,
                     List<TimelineView.Clip> manual, double pendingStart,
                     List<Double> clipSeconds) {
        if (file == null || source == null) {
            return;
        }
        try {
            File parent = file.getParentFile();
            if (parent != null && !parent.exists()) {
                //noinspection ResultOfMethodCallIgnored
                parent.mkdirs();
            }
            JSONObject root = new JSONObject();
            root.put("source", source.getName());
            root.put("size", source.length());
            root.put("mtime", source.lastModified());
            root.put("analysed", analysed);
            root.put("minHits", minHits);
            root.put("minLength", minLengthS);
            root.put("sort", sortMode);
            root.put("rotation", rotation);
            root.put("playhead", playhead);
            JSONArray spans = new JSONArray();
            JSONArray hitCounts = new JSONArray();
            for (int i = 0; i < suggestions.size(); i++) {
                TimelineView.Clip c = suggestions.get(i);
                JSONArray pair = new JSONArray();
                pair.put(c.startS);
                pair.put(c.endS);
                spans.put(pair);
                hitCounts.put(i < hits.size() ? hits.get(i) : 0);
            }
            root.put("spans", spans);
            root.put("hits", hitCounts);
            JSONArray hitArray = new JSONArray();
            for (double t : hitTimes) {
                hitArray.put(t);
            }
            root.put("hitTimes", hitArray);
            JSONArray trace = new JSONArray();
            if (loudnessDb != null && loudnessDb.length > 0) {
                // One value per ten frames: the strip is a picture, not the data
                // the detector works from, so 1 Hz is plenty.
                for (int i = 0; i < loudnessDb.length; i += 10) {
                    trace.put(Math.round(loudnessDb[i] * 10.0) / 10.0);
                }
            }
            root.put("trace", trace);
            JSONArray clipNames = new JSONArray();
            for (File clip : clips) {
                clipNames.put(clip.getName());
            }
            root.put("clips", clipNames);
            JSONArray manualSpans = new JSONArray();
            if (manual != null) {
                for (TimelineView.Clip c : manual) {
                    JSONArray pair = new JSONArray();
                    pair.put(c.startS);
                    pair.put(c.endS);
                    manualSpans.put(pair);
                }
            }
            root.put("manual", manualSpans);
            root.put("pendingStart", pendingStart);
            JSONArray clipLengths = new JSONArray();
            if (clipSeconds != null) {
                for (double d : clipSeconds) {
                    clipLengths.put(d);
                }
            }
            root.put("clipSeconds", clipLengths);

            // Write beside the real file and rename, so a kill mid-write cannot
            // leave a half a state file behind.
            File temp = new File(file.getAbsolutePath() + ".tmp");
            try (FileOutputStream out = new FileOutputStream(temp)) {
                out.write(root.toString().getBytes(StandardCharsets.UTF_8));
            }
            //noinspection ResultOfMethodCallIgnored
            temp.renameTo(file);
        } catch (IOException | JSONException | RuntimeException ignored) {
        }
    }
}
