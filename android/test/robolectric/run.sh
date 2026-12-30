#!/usr/bin/env bash
# Starts the app on a Robolectric JVM: no device, no emulator.
# Needs JDK 17, Maven, and an Android SDK with platforms/android-34.
set -euo pipefail
cd "$(dirname "$0")"

: "${ANDROID_HOME:=/tmp/toolchain/sdk}"
: "${JAVA_HOME:=$(ls -d /tmp/toolchain/dl/jdk-17* | head -1)}"
export JAVA_HOME
export PATH="$JAVA_HOME/bin:$PATH"
WORK=${WORK:-/tmp/rallylens-robolectric}
mkdir -p "$WORK/deps"

if [ ! -f "$WORK/pom.xml" ]; then
cat > "$WORK/pom.xml" <<'POM'
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <groupId>com.sudiq</groupId>
  <artifactId>rallylens-robolectric</artifactId>
  <version>1.0</version>
  <packaging>jar</packaging>
  <repositories>
    <repository><id>google</id><url>https://maven.google.com</url></repository>
  </repositories>
  <dependencies>
    <dependency><groupId>org.robolectric</groupId><artifactId>robolectric</artifactId><version>4.14.1</version></dependency>
    <dependency><groupId>junit</groupId><artifactId>junit</artifactId><version>4.13.2</version></dependency>
  </dependencies>
</project>
POM
fi

"${MVN:-mvn}" -q -B -f "$WORK/pom.xml" dependency:copy-dependencies -DoutputDirectory="$WORK/deps"

# AndroidX ships aars; Robolectric needs the classes.jar inside them.
for a in "$WORK"/deps/*.aar; do
  [ -e "$a" ] || continue
  n=$(basename "$a" .aar)
  mkdir -p "$WORK/aars/$n"
  (cd "$WORK/aars/$n" && unzip -q -o "$a" classes.jar) || true
done

../../build.sh > /dev/null

DEPS=$(ls "$WORK"/deps/*.jar | tr '\n' ':')$(find "$WORK/aars" -name classes.jar | tr '\n' ':')
PLATFORM="$ANDROID_HOME/platforms/android-34/android.jar"
APP=../../build/classes

mkdir -p "$WORK/classes"
javac -encoding UTF-8 -source 11 -target 11 -Xlint:-options \
  -classpath "$PLATFORM:$APP:$DEPS" -d "$WORK/classes" MainActivityStartupTest.java

java -Xmx820m -Drobolectric.dependency.repo.url=https://repo1.maven.org/maven2 \
  -cp "$WORK/classes:$APP:$DEPS:$PLATFORM" \
  org.junit.runner.JUnitCore com.sudiq.rallylens.MainActivityStartupTest
