# Validation — Android 0.3.0

136 Python tests passed, 3 selected-out environment-dependent upstream tests. 70 standalone Java checks passed. Android SDK build and APK signature verification passed.

Python command, from repository root:

```bash
ANDROID_TEST_JAVA_HOME=/path/to/jdk \
ANDROID_TEST_JSON_JAR=/path/to/json-20240303.jar \
FREEFALL_TEST_TCP=1 PYTHONPATH=src \
python3 -m pytest -o addopts='' \
 tests/test_android_live.py tests/test_reliability.py tests/test_live.py tests/test_safety_tasks_capture.py \
 tests/test_android_client.py tests/test_elements.py tests/test_protocol_spec.py \
 tests/test_guide.py tests/test_server.py -q --tb=short \
 -k 'not brain_rejects_browser_origins_and_bad_handshakes and not fallback_starts_capture_and_simulates and not port_probes_do_not_log_handshake_tracebacks'
```

The sandbox denies Unix domain sockets. Shared test transports accept `FREEFALL_TEST_TCP=1`; their default behavior remains unchanged. The three excluded tests use direct local control sockets or raw listener/control startup paths. This run is a scoped regression suite, not the entire repository test suite. One pytest dependency deprecation warning was present.

The Java→Python integration uses the app's actual Wire implementation (with a JVM-only clock shim), bearer authentication, JPEG binary media and acknowledgements. Every client JSON envelope is validated against the existing protocol schema. Android UI/Keystore/accessibility implementations are not emulated by that test.

Java checks:

```bash
cd clients/android
./scripts/test-jvm.sh
```

Build:

```bash
ANDROID_SDK_ROOT=/path/to/android-sdk ./build.sh
```

Built against Android SDK 35 / build-tools 35.0.0 with OpenJDK 21, Java 11 bytecode; minSdk 30, targetSdk 35, versionCode 3, versionName 0.3.0. APK Signature Scheme v3 verified. Gradle configuration is provided but was not used for this build.

No Android device/emulator was attached (`adb devices` returned an empty list). Device installation, overlays, Keystore, event attribution, microphone/TTS, touch effects and end-to-end vision model behavior remain unverified. No paid API credentials were used.

Device acceptance should cover: repeated task replacement; approve then manually modify target; an unrelated animation; text insertion with and without selection; manual scrolling mid-task; Stop during a swipe; locked/protected/password screens; rotation; process restart; invalid pairing; endpoint changes; disconnection; and all annotation shapes. Record success rate and p50/p95 latency rather than treating compilation as product validation.

The continuous Live probe additionally sends voiced PCM without an audio-end message or final transcript, receives a planner action from native partial intent checks while audio continues, sends changed frames, receives PCM voice output, queries the current accessibility tree, draws a text annotation and applies a typed correction in the same backend connection. Its model events and intent answers are synthetic, clearly separated from real-provider performance.
