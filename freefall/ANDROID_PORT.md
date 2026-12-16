# Android port

Android 0.3.0: continuous Live audio/screen and reliability improvements are documented in [OPTIMIZATION_NOTES.md](OPTIMIZATION_NOTES.md), with scoped test evidence in [VALIDATION.md](VALIDATION.md).

The native Android client is in [`clients/android`](clients/android/README.md).
Its English UI follows Freefall's orange palette and companion, while the existing Python planner, provider registry, decision backend and safety gate remain in use.

This checkout contains the original Freefall framework plus an Android MVP, not a fully equivalent desktop replacement. The brain runs on a separate computer/server; the phone connects over the existing v1 WebSocket protocol. See the client README for setup, supported commands, testing evidence and remaining work.

The upstream wire schema is unchanged. Sessions identifying as `Freefall.Android/` receive a phone-specific planner prompt, and desktop instant keyboard mappings are disabled only for those sessions. Existing desktop sessions keep their prior behavior.

The current interaction target and implementation are described in [SKYDIVE_ANDROID_REANALYSIS.md](SKYDIVE_ANDROID_REANALYSIS.md).
