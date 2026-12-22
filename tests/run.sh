#!/usr/bin/env bash
# Runs the JVM tests of the speed work. Needs only a JDK.
set -euo pipefail
cd "$(dirname "$0")/.."
S=app/src/main/java/app/buddy/assistant
OUT=$(mktemp -d)
javac -encoding UTF-8 -d "$OUT" $S/UiSignal.java $S/ActionQueue.java $S/FrameDiff.java $S/StrokeHit.java tests/SpeedTests.java
java -cp "$OUT" app.buddy.assistant.SpeedTests
