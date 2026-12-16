#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p build/test-classes
javac --release 11 -d build/test-classes \
 app/src/main/java/dev/freefall/android/Command.java \
 app/src/main/java/dev/freefall/android/ActionLease.java \
 app/src/main/java/dev/freefall/android/ScreenCheck.java \
 app/src/main/java/dev/freefall/android/TextEdit.java \
 app/src/main/java/dev/freefall/android/FrameGate.java \
 app/src/main/java/dev/freefall/android/Pcm24.java \
 app/src/main/java/dev/freefall/android/SpeechEdges.java \
 app/src/main/java/dev/freefall/android/SafetyClearance.java \
 tests/dev/freefall/android/LiveCoreTest.java \
 tests/dev/freefall/android/CommandTest.java \
 tests/dev/freefall/android/SafetyTest.java
java -cp build/test-classes dev.freefall.android.CommandTest
java -cp build/test-classes dev.freefall.android.SafetyTest

java -cp build/test-classes dev.freefall.android.LiveCoreTest
