# RallyLens Android app

Record a tennis match on the phone, get the rallies back as separate clips.
Everything runs on the device: recording, strike detection, cutting. Nothing is
uploaded anywhere.

## What it does

1. **Record** with the phone propped at the side of the court (camera2, 1080p30,
   AAC audio), or **pick a video** you already recorded.
2. The app decodes the audio track and finds **ball strikes**: short, sharp
   transients that stand out from the recent background (wind, traffic, chatter).
3. Strikes closer together than 6 s are grouped into a **rally**. Two hits
   minimum (serve plus return), clips padded 2 s before the first hit and 2.5 s
   after the last.
4. Each rally is cut out with `MediaExtractor`/`MediaMuxer` **without
   re-encoding**, so a cut takes seconds and the picture is untouched.
5. Clips play in the app and can be saved to `Movies/RallyLens` in the gallery.

The full recording is kept; clips are cut from it.

## Build

No Gradle. `build.sh` runs aapt2 → javac → d8 → zipalign → apksigner against
`android-34` and produces `build/RallyLens.apk` (~33 KB).

    ANDROID_HOME=/path/to/sdk ./build.sh

Needs a JDK 17 and an SDK with `platforms/android-34` and `build-tools/34.0.0`.

## Install

Sideload the APK (Files app on the phone, or `adb install -r build/RallyLens.apk`).
minSdk 26, targetSdk 34, signed with a debug key.

Every build must carry the same signature, or a new APK will not install over
the last one and the only way forward is an uninstall, which deletes the app's
recordings and clips. So the key is stable and kept OUTSIDE this repo: whoever
holds it can sign an APK that installs over Sad's.

- `RALLYLENS_KEYSTORE` (default `/workspace/keystore/rallylens.jks`)
- `RALLYLENS_KEYSTORE_PASS_FILE` (default `/workspace/keystore/pass.txt`)

With neither present the script generates a throwaway key and says so loudly;
that build will not install over an earlier one.

## Tests

Pure-JVM tests for the detector, no device needed:

    javac -d /tmp/t -encoding UTF-8 java/com/sudiq/rallylens/StrikeDetector.java \
        java/com/sudiq/rallylens/EnvelopeBuilder.java \
        test/java/com/sudiq/rallylens/StrikeDetectorTest.java
    java -cp /tmp/t com.sudiq.rallylens.StrikeDetectorTest

`test/robolectric/run.sh` starts the whole app on a Robolectric JVM (no device):
four checks covering startup, the UI, the document picker and the results
screen. All four pass on this build.

`FieldTest` runs the same detector over a real recording's audio
(`ffmpeg -i match.mp4 -vn -ac 1 -ar 16000 -f f32le match.f32`) and can drop
known strikes into real background noise to measure recall.

## Known limits

- Strike detection is audio-only. Ball bounces sound much like hits, so the hit
  count per rally includes bounces: treat it as events, not shots.
- Continuous music or loud commentary produces false strikes. A crowd, wind and
  the odd shout are fine.
- Ball tracking, pose and stroke type are not in this build: they are still the
  research code in the repo root.
- No on-device test has been run yet. The app starts cleanly under Robolectric
  and the detector is tested off-device, but the camera path, the recorder and
  the clip cutting need a run on the phone.
