# Startup test (Robolectric)

Runs `MainActivity` on a JVM with the Android framework supplied by Robolectric.
No device or emulator needed. It catches the crashes that would greet a first
install: a broken `onCreate`, a view that fails to build, a button that throws,
and the results screen drawing a rally row.

It does **not** touch the camera, the recorder or the clip cutter: those need a
real device.

    bash run.sh

Needs JDK 17, Maven (on `PATH`, or set `MVN=/path/to/mvn`), and an SDK with `platforms/android-34`. The script resolves
Robolectric into `$WORK` (default `/tmp/rallylens-robolectric`), builds the APK
first so it tests the same classes that ship, then runs four checks:

1. the activity starts and the Record, Pick a video and Save clips buttons exist;
2. "Pick a video" fires `ACTION_OPEN_DOCUMENT` for `video/*`;
3. tapping Record without permissions asks instead of crashing;
4. the results screen draws "Rally 1 ... 6 hits" and enables Save clips.

All four pass on the 30 Dec 2026 build. (`run.sh` arrives without the
executable bit because it was committed through the web editor; `bash run.sh`
works regardless.)

## Screens, without a phone

`ScreenshotTest` renders the real screens to PNGs using Robolectric's native
graphics mode:

    javac ... ScreenshotTest.java
    java -Dshot.dir=/tmp/shots ... org.junit.runner.JUnitCore com.sudiq.rallylens.ScreenshotTest

It writes `idle.png` and `results.png` at 1080x2160. Thumbnails are black there
because Robolectric cannot decode video; on a phone they are frames from each clip.
