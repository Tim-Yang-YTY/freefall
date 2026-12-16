# Android 0.2.0 reliability release

This release addresses confirmed issues from the Skydive comparison. It is not a claim of feature or latency parity with Skydive.

- Live interruptions revoke target refs, cancel tool work and stop the delegated planner. Late resolver completions cannot dispatch an old action or restore an old target. A stop tool does not cancel its own cleanup.
- Risk output is validated for shape, type, name, range and finite numbers. Missing clearance requires explicit approval, including when ordinary confirmations were switched off. A local keyword heuristic can escalate but cannot clear visual actions.
- Every explicit pause request receives an acknowledgement, even when already paused. Android waits for this acknowledgement before submitting a replacement task.
- Android task authority is versioned. Stale approvals and asynchronous callbacks cannot authorize a later task. Duplicate command IDs are rejected within a session.
- Android verifies a fresh screenshot after approval, checks the target patch and focus identity/content/selection, and preserves unselected text during editing.
- Stop remains visible during screenshots and gestures. Its occupied region is masked from screen transmission; gesture paths intersecting it are rejected. The bar can be dragged and its position survives updates.
- Manual click/scroll/edit accessibility events pause sharing and task execution without automatic resume. Event attribution remains heuristic and requires device testing.
- Guide annotations now render circles, arrows, rectangles and labeled points, with clear and lifecycle cleanup. Identical frames are suppressed with a bounded heartbeat and forced post-action feedback.
- Remote brain sessions support a bearer pairing token. Non-loopback binds require it. The Android secret is Keystore-encrypted and associated with the endpoint; TLS is still required for remote access.
- Relevant upstream resolver/element-table updates from commit `98e1c3279f3461b33b78219e845ab64a439cf6e6` are incorporated. The original v1 wire schema is unchanged.

Known limits: no Android realtime audio bridge yet; no phone/emulator or paid-model validation; no guarantee of canceling a gesture already committed to Android; no generic raw-touch ownership detection; pixel validation is heuristic; all Drive actions still need user confirmation.

## 0.3.0 — realtime interaction is now the primary path

The Android client now starts Freefall Live by default. It streams original 24 kHz PCM through a microphone foreground service and changed screenshots independently of the Send button. Live text shares the same backend conversation. Android accessibility queries feed the original resolver, and phone-specific prompts and an annotate tool replace desktop assumptions.

Native partial transcripts can trigger the original two intent questions and start a bounded first planner step while speech continues. A complete utterance, correction or native tool result takes over incomplete early work. This is provider-dependent and requires a working decider/planner, not just a microphone. Synthetic-model integration tests prove the dispatch path before a final transcript, not real model response speed.

All stop paths revoke Live action epochs, including manual takeover; late resolution cannot regain authority after resume. Risk-reviewed low actions and command-specific approvals avoid a second local prompt in Live; uncertain/high-risk actions still stop for review. PCM voice output and TTS flush on interruption. Foreground notification and overlay expose mute, listen, resume and stop.

This supersedes the 0.2.0 "no Android realtime audio bridge" limitation. Device and real-provider validation are still outstanding.
