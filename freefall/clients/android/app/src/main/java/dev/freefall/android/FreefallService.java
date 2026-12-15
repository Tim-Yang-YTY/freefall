package dev.freefall.android;

import android.accessibilityservice.*;
import android.content.*;
import android.graphics.*;
import android.hardware.HardwareBuffer;
import android.os.*;
import android.speech.tts.TextToSpeech;
import android.view.*;
import android.view.accessibility.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import org.json.*;

public final class FreefallService extends AccessibilityService implements Wire.Listener {
  static FreefallService instance;
  final Handler main = new Handler(Looper.getMainLooper());
  Wire wire;
  WindowManager wm;
  LinearLayout overlay;
  TextView label, replyView, userSpeechView;
  String lastUserSpeech = "";
  TextToSpeech tts;
  String mode = "dry-run", status = "Ready", provider = "Not connected", pendingTask;
  boolean running = false, capturing = false, allowCapture = false, asking = false;
  int seq = 0;
  long generation = 0, windowGeneration = 0;
  Runnable confirmExpiry;
  String confirmId;
  JSONObject pendingCommand;
  final FrameGate frameGate = new FrameGate();
  boolean forceNextFrame;
  final ActionLease lease = new ActionLease();
  boolean waitingPause, injecting, checking;
  long lastScreenshotAt;
  long agentInputUntil;
  volatile boolean liveRequested, liveOn, micWanted;
  boolean userPaused, liveResetPending, receivedVoice;
  final SpeechEdges speechEdges = new SpeechEdges();
  final SafetyClearance clearance = new SafetyClearance();
  final java.util.concurrent.atomic.AtomicInteger queuedAudio =
      new java.util.concurrent.atomic.AtomicInteger();
  int droppedAudio;
  final java.util.concurrent.atomic.AtomicInteger audioOverflows =
      new java.util.concurrent.atomic.AtomicInteger();
  String activeTaskId;
  String lastReply = "";
  int controlX = -1, controlY = -1;
  Runnable captureJob;
  final ArrayList<View> annotations = new ArrayList<>();
  final LinkedHashMap<Integer, Mapping> frames = new LinkedHashMap<>();

  static final class Mapping {
    int width, height, screenW, screenH, window;
    String pkg;
    long at, version;
    byte[] jpeg;
  }

  @Override
  public void onServiceConnected() {
    instance = this;
    wm = (WindowManager) getSystemService(WINDOW_SERVICE);
    tts = new TextToSpeech(this, s -> {});
    refresh();
  }

  @Override
  public void onAccessibilityEvent(AccessibilityEvent e) {
    if (getPackageName().contentEquals(e.getPackageName() == null ? "" : e.getPackageName()))
      return;
    int type = e.getEventType();
    if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) windowGeneration++;
    boolean manual =
        type == AccessibilityEvent.TYPE_VIEW_CLICKED
            || type == AccessibilityEvent.TYPE_VIEW_SCROLLED
            || type == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED;
    if (running
        && allowCapture
        && pendingTask == null
        && manual
        && !injecting
        && e.getEventTime() > agentInputUntil) {
      pause("Paused · you took control");
    } else if (running && allowCapture && pendingTask == null && !asking && !capturing) {
      scheduleCapture(350);
    }
  }

  @Override
  public void onInterrupt() {
    stop("Interrupted");
  }

  @Override
  public void onDestroy() {
    stop("Service stopped");
    if (tts != null) tts.shutdown();
    instance = null;
    super.onDestroy();
  }

  void refresh() {
    MainActivity.refreshCurrent();
  }

  void tell(String s) {
    status = s;
    refresh();
    if (label != null) label.setText("Freefall  ·  " + s);
  }

  void log(String kind, String s) {
    Store.record(this, kind, s);
    refresh();
  }

  void startSession(String m) {
    startSession(m, false);
  }

  void startSession(String m, boolean useLive) {
    stop("Ready");
    liveRequested = useLive;
    liveOn = false;
    micWanted = useLive;
    userPaused = false;
    liveResetPending = false;
    mode = m;
    running = true;
    seq = 0;
    lease.newSession();
    frameGate.reset();
    frames.clear();
    lastReply = "";
    long g = ++generation;
    try {
      String pairing = TokenVault.read(this);
      if ("wss".equals(Wire.valid(Store.url(this)).getScheme()) && pairing.isEmpty())
        throw new IllegalArgumentException("Add the brain pairing token in Settings first");
      wire =
          new Wire(
              Store.url(this),
              pairing,
              new Wire.Listener() {
                public void event(String t, JSONObject d) {
                  main.post(
                      () -> {
                        if (g == generation) receive(t, d);
                      });
                }

                public void audio(byte[] pcm) {
                  main.post(
                      () -> {
                        if (g == generation
                            && liveOn
                            && !userPaused
                            && Store.p(FreefallService.this).getBoolean("speak", true)) {
                          receivedVoice = true;
                          if (tts != null) tts.stop();
                          LiveAudioService audio = LiveAudioService.instance;
                          if (audio != null) audio.voice(pcm);
                        }
                      });
                }

                public void failure(String r) {
                  main.post(
                      () -> {
                        if (g == generation && running) stop(r);
                      });
                }
              });
      if ("wss".equals(wire.getURI().getScheme()))
        wire.setSocketFactory(javax.net.ssl.SSLSocketFactory.getDefault());
      wire.connect();
      showCompact();
      tell("Connecting…");
      main.postDelayed(
          () -> {
            if (g == generation && wire != null && !wire.ready) stop("Connection timed out");
          },
          12000);
    } catch (Exception e) {
      stop(e.getMessage());
    }
  }

  void cancelApproval() {
    asking = false;
    pendingCommand = null;
    confirmId = null;
    if (confirmExpiry != null) main.removeCallbacks(confirmExpiry);
    clearAnnotations();
  }

  void pause(String reason) {
    if (!running) return;
    if (liveOn) {
      userPaused = true;
      liveResetPending = false;
      micWanted = false;
      LiveAudioService audio = LiveAudioService.instance;
      if (audio != null) {
        audio.stopRecording();
        audio.flushVoice();
      }
    }
    clearance.clear();
    lease.invalidate();
    allowCapture = false;
    capturing = false;
    checking = false;
    pendingTask = null;
    waitingPause = false;
    activeTaskId = null;
    if (captureJob != null) main.removeCallbacks(captureJob);
    cancelApproval();
    frames.clear();
    if (tts != null) tts.stop();
    if (wire != null)
      wire.event(
          "computer.input.nack",
          Wire.obj("scope", "user-input", "cmd_ids", new JSONArray(), "released", new JSONArray()));
    tell(reason);
    showCompact();
  }

  void submit(String task) {
    if (!running || wire == null || !wire.ready) {
      tell("Start a session first");
      return;
    }
    if (liveOn) {
      log("You", task);
      userPaused = false;
      liveResetPending = true;
      lease.invalidate();
      clearance.clear();
      cancelApproval();
      allowCapture = false;
      capturing = false;
      checking = false;
      frames.clear();
      pendingTask = task;
      wire.event(
          "computer.input.nack",
          Wire.obj("scope", "user-input", "cmd_ids", new JSONArray(), "released", new JSONArray()));
      tell("Updating the current conversation…");
      return;
    }
    pause("Stopping previous task…");
    pendingTask = task;
    waitingPause = true;
    log("You", task);
    // Paused is emitted only after the old planner has stopped. Do not start
    // another task based on a timer while the server is still busy.
    long g = generation, ticket = lease.revision();
    main.postDelayed(
        () -> {
          if (g == generation && ticket == lease.revision() && waitingPause)
            stop("Brain did not confirm pause. Reconnect.");
        },
        5000);
  }

  void scheduleCapture(long delay) {
    if (!running || !allowCapture) return;
    if (captureJob != null) main.removeCallbacks(captureJob);
    long g = generation, ticket = lease.revision();
    captureJob =
        () -> {
          if (g == generation && lease.valid(ticket)) tick();
        };
    main.postDelayed(captureJob, delay);
  }

  void stop(String reason) {
    running = false;
    liveOn = false;
    liveRequested = false;
    micWanted = false;
    userPaused = false;
    liveResetPending = false;
    clearance.clear();
    speechEdges.reset();
    stopService(new Intent(this, LiveAudioService.class));
    lease.invalidate();
    waitingPause = false;
    activeTaskId = null;
    injecting = false;
    checking = false;
    if (captureJob != null) main.removeCallbacks(captureJob);
    clearAnnotations();
    allowCapture = false;
    capturing = false;
    asking = false;
    pendingTask = null;
    generation++;
    pendingCommand = null;
    confirmId = null;
    if (confirmExpiry != null) main.removeCallbacks(confirmExpiry);
    if (tts != null) tts.stop();
    Wire old = wire;
    wire = null;
    if (old != null) {
      try {
        old.event(
            "computer.input.nack",
            Wire.obj("scope", "escape", "cmd_ids", new JSONArray(), "released", new JSONArray()));
        old.close();
      } catch (Exception ignored) {
      }
    }
    removeOverlay();
    frames.clear();
    status = reason;
    refresh();
  }

  @Override
  public void failure(String reason) {
    main.post(
        () -> {
          if (running) stop(reason);
        });
  }

  @Override
  public void event(String type, JSONObject d) {
    main.post(() -> receive(type, d));
  }

  void receive(String type, JSONObject d) {
    if (!running || wire == null) return;
    try {
      switch (type) {
        case "transport.open":
          android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
          wm.getDefaultDisplay().getRealMetrics(dm);
          wire.event(
              "session.create",
              Wire.obj(
                  "client",
                  "Freefall.Android/0.3",
                  "displays",
                  new JSONArray()
                      .put(
                          Wire.obj(
                              "id",
                              0,
                              "width_pt",
                              dm.widthPixels,
                              "height_pt",
                              dm.heightPixels,
                              "scale",
                              1,
                              "origin",
                              new JSONArray().put(0).put(0))),
                  "modes",
                  new JSONArray().put("dry-run").put("drive").put("guide"),
                  "mode",
                  mode,
                  "input_backend",
                  "android-accessibility",
                  "drive_consent",
                  "drive".equals(mode),
                  "capabilities",
                  liveRequested
                      ? new JSONArray().put("live").put("ax.query").put("voice.out")
                      : new JSONArray(),
                  "capture",
                  "screen",
                  "confirmations",
                  true));
          break;
        case "session.created":
          provider = d.optString("provider", "Unknown");
          tell("Connected · " + mode);
          log("Session", provider + " · " + mode);
          if (liveRequested) {
            String selected = Store.p(this).getString("live_provider", "").trim();
            wire.event(
                "live.start", selected.isEmpty() ? Wire.obj() : Wire.obj("provider", selected));
            tell("Starting Live voice + screen…");
          }
          break;
        case "live.state":
          if (!d.optBoolean("on")) {
            stop(d.optString("error", "Live session ended"));
            break;
          }
          liveOn = true;
          userPaused = false;
          liveResetPending = false;
          provider = d.optString("provider", provider);
          lease.arm();
          allowCapture = true;
          frameGate.reset();
          forceNextFrame = true;
          scheduleCapture(350);
          LiveAudioService audio = LiveAudioService.instance;
          if (audio != null && micWanted) audio.startRecording();
          tell("Live · listening and watching");
          showCompact();
          break;
        case "live.transcript":
          if (userPaused) break;
          String transcript = d.optString("text");
          if ("agent".equals(d.optString("role"))) {
            lastReply = transcript;
            if (replyView != null) {
              replyView.setText(transcript);
              replyView.setVisibility(View.VISIBLE);
            } else showCompact();
            if (d.optBoolean("final")) {
              log("Freefall", transcript);
              if (!receivedVoice && tts != null && Store.p(this).getBoolean("speak", true))
                tts.speak(transcript, TextToSpeech.QUEUE_FLUSH, null, "live");
              receivedVoice = false;
            }
          } else {
            lastUserSpeech = transcript;
            if (userSpeechView != null) {
              userSpeechView.setText("You: " + transcript);
              userSpeechView.setVisibility(View.VISIBLE);
            }
            if (d.optBoolean("final")) log("You · voice", transcript);
          }
          break;
        case "live.activity":
          if (d.optBoolean("interrupted")) {
            if (tts != null) tts.stop();
            LiveAudioService voice = LiveAudioService.instance;
            if (voice != null) voice.flushVoice();
            clearance.clear();
            cancelApproval();
            lease.invalidate();
            capturing = false;
            checking = false;
            if (liveOn && !userPaused && !liveResetPending) {
              lease.arm();
              allowCapture = true;
              forceNextFrame = true;
              scheduleCapture(350);
            }
          }
          if (!userPaused && d.optBoolean("active"))
            tell("user".equals(d.optString("who")) ? "Live · hearing you" : "Live · working");
          break;
        case "ax.query":
          sendAccessibility(d.optString("query_id"));
          break;
        case "computer.safety.finished":
          if (liveOn && lease.valid(lease.revision()))
            clearance.reviewed(
                d.optString("cmd_id"),
                lease.revision(),
                d.optString("outcome"),
                d.optDouble("risk", Double.NaN));
          break;
        case "computer.label.updated":
          String updated = d.optString("label", "Ready");
          if ("Paused".equals(updated) && liveOn) {
            if (liveResetPending && !userPaused) {
              liveResetPending = false;
              lease.arm();
              clearance.clear();
              allowCapture = true;
              forceNextFrame = true;
              frameGate.reset();
              scheduleCapture(350);
              tell("Live · listening and watching");
            } else if (userPaused) {
              allowCapture = false;
              lease.invalidate();
              tell("Paused · tap Resume");
            }
            break;
          }
          if ("Paused".equals(updated) && waitingPause && pendingTask != null) {
            waitingPause = false;
            lease.arm();
            allowCapture = true;
            frames.clear();
            frameGate.reset();
            tell("Switch to your target app…");
            scheduleCapture(2500);
          } else if ("Paused".equals(updated)) {
            lease.invalidate();
            allowCapture = false;
            cancelApproval();
            frames.clear();
            tell("Paused · submit a task to continue");
            showCompact();
          } else if (lease.valid(lease.revision())) tell(updated);
          break;
        case "say":
          if (!lease.valid(lease.revision())) break;
          String spoken = d.optString("text");
          lastReply = spoken;
          showCompact();
          log("Freefall", spoken);
          if (Store.p(this).getBoolean("speak", true) && tts != null)
            tts.speak(spoken, TextToSpeech.QUEUE_ADD, null, "freefall");
          break;
        case "task.updated":
          log("Task · " + d.optString("state"), d.optString("title"));
          String state = d.optString("state"), taskId = d.optString("task_id");
          if ("active".equals(state)
              && pendingTask == null
              && !waitingPause
              && lease.valid(lease.revision())) activeTaskId = taskId;
          if (taskId.equals(activeTaskId) && ("done".equals(state) || "stopped".equals(state))) {
            if (!liveOn) {
              allowCapture = false;
              lease.invalidate();
            }
            cancelApproval();
            activeTaskId = null;
            tell(liveOn ? "Live · ready for your next instruction" : "Task " + state);
            showCompact();
          }
          break;
        case "computer.commands":
          JSONArray a = d.getJSONArray("cmds");
          if (a.length() != 1) {
            stop("Unsupported command batch");
            break;
          }
          handle(a.getJSONObject(0));
          break;
        case "confirm.request":
          confirmBrain(d);
          break;
        case "ink.draw":
          if (lease.valid(lease.revision())) showInk(d);
          break;
        case "error":
          log("Error", d.optString("message"));
          if (liveOn && !userPaused && "task".equals(d.optString("code"))) {
            clearance.clear();
            cancelApproval();
            lease.invalidate();
            lease.arm();
            forceNextFrame = true;
            allowCapture = true;
            tell("Live · planner failed; you can keep speaking");
            scheduleCapture(350);
          } else pause(d.optString("message", "Brain error"));
          break;
      }
    } catch (Exception e) {
      stop("Invalid brain event");
    }
  }

  void setMicrophone(boolean enabled) {
    if (!liveOn || userPaused) return;
    LiveAudioService audio = LiveAudioService.instance;
    if (enabled && audio == null) {
      tell("Open Freefall to enable the microphone");
      return;
    }
    micWanted = enabled;
    speechEdges.reset();
    if (audio != null) {
      if (enabled) audio.startRecording();
      else audio.stopRecording();
      audio.updateNotification();
    }
    tell(enabled ? "Live · listening and watching" : "Live · microphone muted");
    showCompact();
  }

  void resumeLive() {
    if (!liveOn) return;
    if (LiveAudioService.instance == null) {
      tell("Open Freefall and restart Live to use the microphone");
      return;
    }
    userPaused = false;
    micWanted = true;
    liveResetPending = true;
    clearance.clear();
    cancelApproval();
    lease.invalidate();
    capturing = false;
    checking = false;
    frames.clear();
    frameGate.reset();
    wire.event(
        "computer.input.nack",
        Wire.obj("scope", "user-input", "cmd_ids", new JSONArray(), "released", new JSONArray()));
    LiveAudioService.instance.startRecording();
    tell("Resuming Live…");
    showCompact();
  }

  void audioFailure(String reason) {
    main.post(
        () -> {
          if (running && liveOn) pause(reason);
        });
  }

  void acceptPcm(
      byte[] pcm, long capturedAt, long ownerGeneration, LiveAudioService source, long token) {
    if (queuedAudio.incrementAndGet() > 6) {
      queuedAudio.decrementAndGet();
      if (audioOverflows.incrementAndGet() == 12)
        audioFailure("Live audio cannot keep up. Resume to retry.");
      return;
    }
    main.post(
        () -> {
          try {
            if (ownerGeneration != generation
                || !liveOn
                || userPaused
                || !micWanted
                || wire == null
                || !source.current(token)) return;
            if (SystemClock.elapsedRealtime() - capturedAt > 250) {
              if (++droppedAudio > 12)
                pause("Audio is delayed. Resume after the device catches up.");
              return;
            }
            boolean onset = speechEdges.start(pcm, capturedAt);
            if (onset
                && (injecting
                    || checking
                    || pendingCommand != null
                    || activeTaskId != null
                    || "Working".equals(status)
                    || receivedVoice
                    || (tts != null && tts.isSpeaking()))) {
              liveResetPending = true;
              clearance.clear();
              cancelApproval();
              lease.invalidate();
              allowCapture = false;
              capturing = false;
              checking = false;
              frames.clear();
              if (tts != null) tts.stop();
              source.flushVoice();
              wire.event(
                  "computer.input.nack",
                  Wire.obj(
                      "scope",
                      "user-input",
                      "cmd_ids",
                      new JSONArray(),
                      "released",
                      new JSONArray()));
              tell("Live · following your correction");
            }
            if (wire.audio(pcm)) {
              droppedAudio = 0;
              audioOverflows.set(0);
            } else if (++droppedAudio > 12)
              pause("Connection is too slow for live audio. Resume to retry.");
          } finally {
            queuedAudio.decrementAndGet();
          }
        });
  }

  void sendAccessibility(String query) {
    JSONArray elements = new JSONArray(), windows = new JSONArray();
    Mapping mapping = frames.get(seq);
    String app = null;
    AccessibilityNodeInfo root = getRootInActiveWindow();
    try {
      if (mapping != null
          && root != null
          && lease.valid(lease.revision())
          && !userPaused
          && mapping.window == root.getWindowId()
          && mapping.pkg.equals(String.valueOf(root.getPackageName()))
          && !getPackageName().equals(mapping.pkg)
          && !hasPassword(root, 0)) {
        app = mapping.pkg;
        collectNodes(root, mapping, elements, new int[] {0}, 0);
        windows.put(new JSONArray().put(0).put(0).put(mapping.width).put(mapping.height));
      }
    } finally {
      if (root != null) root.recycle();
    }
    wire.event(
        "ax.result",
        Wire.obj(
            "query_id",
            query,
            "app",
            app == null ? JSONObject.NULL : app,
            "elements",
            elements,
            "windows",
            windows,
            "frame",
            new JSONArray()
                .put(mapping == null ? 0 : mapping.width)
                .put(mapping == null ? 0 : mapping.height)));
  }

  void collectNodes(
      AccessibilityNodeInfo node, Mapping map, JSONArray out, int[] visited, int depth) {
    if (node == null
        || node.isPassword()
        || depth > 25
        || ++visited[0] > 750
        || out.length() >= 150) return;
    if (node.isVisibleToUser()) {
      Rect rect = new Rect();
      node.getBoundsInScreen(rect);
      if (rect.intersect(0, 0, map.screenW, map.screenH) && rect.width() > 0 && rect.height() > 0) {
        String klass = String.valueOf(node.getClassName());
        String role =
            node.isEditable()
                ? "AXTextField"
                : klass.contains("CheckBox")
                    ? "AXCheckBox"
                    : node.isClickable() ? "AXButton" : "AXStaticText";
        String text = node.getText() == null ? "" : node.getText().toString();
        String label =
            node.getContentDescription() == null ? "" : node.getContentDescription().toString();
        if (node.isClickable() || node.isEditable() || !text.isEmpty() || !label.isEmpty()) {
          JSONObject el =
              Wire.obj(
                  "role",
                  role,
                  "x",
                  rect.left * map.width / map.screenW,
                  "y",
                  rect.top * map.height / map.screenH,
                  "w",
                  Math.max(1, rect.width() * map.width / map.screenW),
                  "h",
                  Math.max(1, rect.height() * map.height / map.screenH),
                  "enabled",
                  node.isEnabled());
          try {
            if (!text.isEmpty())
              el.put(
                  node.isEditable() ? "value" : "title",
                  text.substring(0, Math.min(180, text.length())));
            if (!label.isEmpty())
              el.put("label", label.substring(0, Math.min(180, label.length())));
            if (node.getViewIdResourceName() != null) el.put("id", node.getViewIdResourceName());
            if (node.getHintText() != null) el.put("placeholder", node.getHintText().toString());
          } catch (JSONException ignored) {
          }
          out.put(el);
        }
      }
    }
    for (int i = 0; i < node.getChildCount() && visited[0] < 750 && out.length() < 150; i++) {
      AccessibilityNodeInfo child = node.getChild(i);
      if (child != null) {
        try {
          collectNodes(child, map, out, visited, depth + 1);
        } finally {
          child.recycle();
        }
      }
    }
  }

  void tick() {
    if (!running || !allowCapture || capturing || checking) return;
    long g = generation, ticket = lease.revision();
    capture(
        () -> {
          if (g == generation && lease.valid(ticket) && allowCapture) scheduleCapture(650);
        });
  }

  boolean hasPassword(AccessibilityNodeInfo n, int depth) {
    if (n == null) return false;
    if (depth > 40) return true; // Unknown deep content must not be treated as safe.
    if (n.isVisibleToUser() && n.isPassword()) return true;
    for (int i = 0; i < n.getChildCount(); i++) {
      AccessibilityNodeInfo c = n.getChild(i);
      if (c != null) {
        boolean p = hasPassword(c, depth + 1);
        c.recycle();
        if (p) return true;
      }
    }
    return false;
  }

  void capture(Runnable next) {
    if (liveOn && wire != null && wire.queuedBytes() > 4096) {
      next.run();
      return;
    }
    AccessibilityNodeInfo root = getRootInActiveWindow();
    if (root == null) {
      next.run();
      return;
    }
    String pkg = String.valueOf(root.getPackageName());
    int win = root.getWindowId();
    if (pkg.equals(getPackageName()) || hasPassword(root, 0)) {
      root.recycle();
      tell(
          pkg.equals(getPackageName())
              ? "Switch to your target app"
              : "Paused on a password screen");
      next.run();
      return;
    }
    root.recycle();
    if (asking && !liveOn) {
      next.run();
      return;
    }
    capturing = true;
    long g = generation, ticket = lease.revision();
    long version = windowGeneration;
    for (View annotation : annotations) annotation.setVisibility(View.INVISIBLE);
    main.postDelayed(
        () -> {
          if (g != generation || !running || !lease.valid(ticket)) return;
          lastScreenshotAt = SystemClock.uptimeMillis();
          takeScreenshot(
              Display.DEFAULT_DISPLAY,
              getMainExecutor(),
              new TakeScreenshotCallback() {
                public void onFailure(int code) {
                  if (g != generation || !lease.valid(ticket)) return;
                  capturing = false;
                  for (View annotation : annotations) annotation.setVisibility(View.VISIBLE);
                  if (code == ERROR_TAKE_SCREENSHOT_SECURE_WINDOW) {
                    stop("Protected screen · sharing stopped");
                    return;
                  }
                  tell("Screen capture unavailable (" + code + ")");
                  next.run();
                }

                public void onSuccess(ScreenshotResult result) {
                  HardwareBuffer buffer = result.getHardwareBuffer();
                  Bitmap hardware = null, small = null;
                  try {
                    if (g != generation || !running || !lease.valid(ticket)) return;
                    AccessibilityNodeInfo current = getRootInActiveWindow();
                    boolean same =
                        current != null
                            && win == current.getWindowId()
                            && pkg.equals(String.valueOf(current.getPackageName()))
                            && !hasPassword(current, 0)
                            && version == windowGeneration;
                    if (current != null) current.recycle();
                    if (!same) return;
                    Bitmap wrapped = Bitmap.wrapHardwareBuffer(buffer, result.getColorSpace());
                    if (wrapped == null) throw new IOException();
                    hardware = wrapped.copy(Bitmap.Config.ARGB_8888, true);
                    wrapped.recycle();
                    maskControls(hardware);
                    int sw = hardware.getWidth(), sh = hardware.getHeight();
                    float scale = Math.min(1f, 1280f / Math.max(sw, sh));
                    small =
                        Bitmap.createScaledBitmap(
                            hardware, Math.round(sw * scale), Math.round(sh * scale), true);
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    small.compress(Bitmap.CompressFormat.JPEG, 75, out);
                    Mapping map = new Mapping();
                    map.width = small.getWidth();
                    map.height = small.getHeight();
                    map.screenW = sw;
                    map.screenH = sh;
                    map.pkg = pkg;
                    map.window = win;
                    map.at = SystemClock.elapsedRealtime();
                    map.version = version;
                    map.jpeg = out.toByteArray();
                    if (!frameGate.shouldSend(
                        map.jpeg,
                        SystemClock.uptimeMillis(),
                        pendingTask != null || forceNextFrame)) return;
                    forceNextFrame = false;
                    int n = ++seq;
                    frames.put(n, map);
                    while (frames.size() > 30) frames.remove(frames.keySet().iterator().next());
                    wire.event(
                        "client.state",
                        Wire.obj(
                            "held",
                            new JSONArray(),
                            "pointer",
                            Wire.obj("x", 0, "y", 0),
                            "frontmost_app",
                            pkg,
                            "drive_consent",
                            "drive".equals(mode)));
                    wire.frame(out.toByteArray(), n, map.width, map.height);
                    if (pendingTask != null) {
                      wire.event("input.text.append", Wire.obj("text", pendingTask));
                      pendingTask = null;
                      tell("Thinking…");
                    }
                  } catch (Exception e) {
                    tell("Could not send screen");
                  } finally {
                    if (small != null && small != hardware) small.recycle();
                    if (hardware != null) hardware.recycle();
                    buffer.close();
                    if (g == generation && lease.valid(ticket)) {
                      capturing = false;
                      for (View annotation : annotations) annotation.setVisibility(View.VISIBLE);
                      next.run();
                    }
                  }
                }
              });
        },
        30);
  }

  void handle(JSONObject item) {
    String id = item.optString("cmd_id");
    if (pendingCommand != null) {
      ack(id, false, "busy", null);
      return;
    }
    if (!lease.claim(id)) {
      ack(id, false, "stale_target", null);
      return;
    }
    final long ticket = lease.revision();
    try {
      Command c = new Command(item.getString("line"));
      log("Step", c.raw);
      if (!mode.equals(item.optString("mode")))
        throw new IllegalArgumentException("Session mode mismatch");
      if (!c.mutates()) {
        if ("wait".equals(c.verb)) {
          long g = generation;
          main.postDelayed(
              () -> {
                if (g == generation && lease.valid(ticket)) ack(id, true, null, "noop");
              },
              (long) c.num(0));
        } else {
          if ("clear".equals(c.verb)) clearAnnotations();
          if (Arrays.asList("point", "circle", "arrow", "highlight", "inspect").contains(c.verb))
            showHint(c, item);
          ack(id, true, null, "noop");
        }
        return;
      }
      if ("dry-run".equals(mode)) {
        ack(id, true, null, "dry-run");
        tell("Preview · " + c.raw);
        return;
      }
      if (!"drive".equals(mode)) throw new IllegalArgumentException("Guide never acts");
      Mapping m = frames.get(item.optInt("frame_seq", -1));
      checkMapping(m);
      final FocusSnapshot focus = "type".equals(c.verb) ? focusSnapshot() : null;
      if (liveOn && clearance.consume(id, ticket)) {
        verifyAndPerform(c, m, id, focus, ticket);
        return;
      }
      pendingCommand = item;
      ask(
          "Allow this action?",
          "type".equals(c.verb)
              ? "Insert at the current cursor / replace the selected range:\n" + c.a.get(0)
              : c.raw,
          () -> {
            pendingCommand = null;
            try {
              if (!lease.valid(ticket)) return;
              checkMapping(m);
              verifyAndPerform(c, m, id, focus, ticket);
            } catch (Exception e) {
              ack(id, false, "stale_target", null);
            }
          },
          () -> {
            pendingCommand = null;
            if (lease.valid(ticket)) ack(id, false, "denied", null);
          });
    } catch (Exception e) {
      ack(id, false, "bad_command", null);
      tell(e.getMessage());
    }
  }

  void checkMapping(Mapping m) {
    AccessibilityNodeInfo n = getRootInActiveWindow();
    boolean ok =
        m != null
            && n != null
            && m.window == n.getWindowId()
            && m.pkg.equals(String.valueOf(n.getPackageName()))
            && m.version == windowGeneration
            && SystemClock.elapsedRealtime() - m.at < 30000
            && !hasPassword(n, 0);
    if (n != null) n.recycle();
    android.util.DisplayMetrics d = new android.util.DisplayMetrics();
    wm.getDefaultDisplay().getRealMetrics(d);
    if (!ok || m.screenW != d.widthPixels || m.screenH != d.heightPixels)
      throw new IllegalArgumentException("Screen changed. Ask again.");
  }

  float x(Command c, int i, Mapping m) {
    float v = c.num(i);
    if (v < 0 || v >= m.width) throw new IllegalArgumentException("Off-screen X");
    return v * m.screenW / m.width;
  }

  float y(Command c, int i, Mapping m) {
    float v = c.num(i);
    if (v < 0 || v >= m.height) throw new IllegalArgumentException("Off-screen Y");
    return v * m.screenH / m.height;
  }

  void perform(Command c, Mapping m, String id, FocusSnapshot expected) {
    if (!running) return;
    if ("press".equals(c.verb)) {
      String key = c.a.get(0);
      int action =
          "home".equals(key)
              ? GLOBAL_ACTION_HOME
              : "recents".equals(key) ? GLOBAL_ACTION_RECENTS : GLOBAL_ACTION_BACK;
      agentInputUntil = SystemClock.uptimeMillis() + 700;
      ack(id, performGlobalAction(action), "action_failed", "hid-events");
      return;
    }
    if ("type".equals(c.verb)) {
      AccessibilityNodeInfo root = getRootInActiveWindow(),
          node = root == null ? null : root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
      boolean ok = false;
      try {
        if (node != null
            && node.isEditable()
            && !node.isPassword()
            && expected != null
            && expected.matches(node)) {
          String before = String.valueOf(node.getText() == null ? "" : node.getText());
          String after =
              TextEdit.insert(
                  before, node.getTextSelectionStart(), node.getTextSelectionEnd(), c.a.get(0));
          Bundle args = new Bundle();
          args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, after);
          agentInputUntil = SystemClock.uptimeMillis() + 700;
          ok = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
          if (ok) {
            Bundle selection = new Bundle();
            int cursor = expected.start + c.a.get(0).length();
            selection.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, cursor);
            selection.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, cursor);
            node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selection);
          }
        }
      } finally {
        if (node != null) node.recycle();
        if (root != null) root.recycle();
      }
      ack(id, ok, "stale_target", "ax-value");
      return;
    }
    Path path = new Path();
    float px = x(c, 0, m), py = y(c, 1, m);
    path.moveTo(px, py);
    long duration = 80;
    if ("drag".equals(c.verb)) {
      path.lineTo(x(c, 2, m), y(c, 3, m));
      duration = 450;
    }
    if ("scroll".equals(c.verb)) {
      float dx = c.num(2) * m.screenW / m.width, dy = c.num(3) * m.screenH / m.height;
      path.lineTo(
          Math.max(2, Math.min(m.screenW - 2, px - dx)),
          Math.max(2, Math.min(m.screenH - 2, py - dy)));
      duration = 400;
    }
    GestureDescription.Builder builder =
        new GestureDescription.Builder()
            .addStroke(new GestureDescription.StrokeDescription(path, 0, duration));
    if ("double".equals(c.verb))
      builder.addStroke(new GestureDescription.StrokeDescription(path, 160, 80));
    // Never hide Stop. Refuse any path that intersects its bounds instead.
    if (pathBlocked(path)) {
      ack(id, false, "off_target_window", null);
      tell("Move the floating controls away from the target");
      return;
    }
    injecting = true;
    agentInputUntil = SystemClock.uptimeMillis() + duration + 500;
    long g = generation, ticket = lease.revision();
    boolean posted =
        dispatchGesture(
            builder.build(),
            new GestureResultCallback() {
              public void onCompleted(GestureDescription d) {
                if (g == generation) {
                  injecting = false;
                  if (lease.valid(ticket)) ack(id, true, null, "hid-events");
                }
              }

              public void onCancelled(GestureDescription d) {
                if (g == generation) {
                  injecting = false;
                  if (lease.valid(ticket)) ack(id, false, "gesture_cancelled", null);
                }
              }
            },
            main);
    if (!posted) {
      injecting = false;
      ack(id, false, "gesture_rejected", null);
    }
  }

  void ack(String id, boolean ok, String error, String via) {
    if (wire == null || !running) return;
    if (ok) {
      forceNextFrame = true;
      if (allowCapture) scheduleCapture(400);
    }
    JSONObject r = Wire.obj("cmd_id", id, "ok", ok, "at", wire.now());
    try {
      if (!ok) r.put("error", error == null ? "action_failed" : error);
      if (via != null) r.put("observed", Wire.obj("via", via));
      wire.event("computer.command.results", Wire.obj("results", new JSONArray().put(r)));
    } catch (Exception ignored) {
    }
    showCompact();
  }

  void confirmBrain(JSONObject d) {
    if (!lease.valid(lease.revision())) {
      wire.event(
          "confirm.reply", Wire.obj("confirm_id", d.optString("confirm_id"), "approved", false));
      return;
    }
    final long ticket = lease.revision();
    if (asking) {
      wire.event(
          "confirm.reply", Wire.obj("confirm_id", d.optString("confirm_id"), "approved", false));
      return;
    }
    confirmId = d.optString("confirm_id");
    String id = confirmId;
    final String commandId = d.optString("cmd_id");
    ask(
        "Freefall needs your approval",
        d.optString("summary"),
        () -> {
          if (wire != null && lease.valid(ticket)) {
            if (liveOn) clearance.approved(commandId, ticket);
            wire.event("confirm.reply", Wire.obj("confirm_id", id, "approved", true));
          }
        },
        () -> {
          if (wire != null && lease.valid(ticket))
            wire.event("confirm.reply", Wire.obj("confirm_id", id, "approved", false));
        });
  }

  void ask(String title, String body, Runnable yes, Runnable no) {
    final long ticket = lease.revision();
    asking = true;
    removeOverlay();
    overlay = Ui.card(this);
    overlay.addView(Ui.text(this, title, 16, Ui.INK, true));
    TextView details = Ui.text(this, body, 14, Ui.MUTED, false);
    details.setMaxLines(5);
    overlay.addView(details);
    Ui.gap(overlay, 12);
    LinearLayout row = Ui.row(this);
    Button deny =
        Ui.button(
            this,
            "Deny",
            false,
            () -> {
              if (lease.valid(ticket)) finishAsk(no);
            });
    Button allow =
        Ui.button(
            this,
            "Allow once",
            true,
            () -> {
              if (lease.valid(ticket)) finishAsk(yes);
            });
    row.addView(deny, new LinearLayout.LayoutParams(0, -2, 1));
    row.addView(allow, new LinearLayout.LayoutParams(0, -2, 1));
    overlay.addView(row);
    overlay.addView(Ui.button(this, "Stop everything", false, () -> stop("Stopped")));
    attachOverlay(false);
    confirmExpiry =
        () -> {
          if (asking && lease.valid(ticket)) finishAsk(no);
        };
    main.postDelayed(confirmExpiry, 20000);
  }

  void finishAsk(Runnable r) {
    if (!asking) return;
    asking = false;
    if (confirmExpiry != null) main.removeCallbacks(confirmExpiry);
    showCompact();
    clearAnnotations();
    r.run();
  }

  void showHint(Command c, JSONObject item) {
    showHint(c, item, "", false, 0xFFFF6233, 0xDD15171C, 5000);
  }

  void showHint(
      Command c,
      JSONObject item,
      String labelText,
      boolean note,
      int color,
      int background,
      int ttl) {
    Mapping mapping = frames.get(item.optInt("frame_seq", -1));
    if (mapping == null) return;
    while (annotations.size() >= 8) {
      View oldest = annotations.remove(0);
      try {
        wm.removeView(oldest);
      } catch (Exception ignored) {
      }
    }
    AnnotationView drawing = new AnnotationView(this, c, mapping.width, mapping.height);
    drawing.label = labelText;
    drawing.note = note;
    drawing.color = color;
    drawing.background = background;
    WindowManager.LayoutParams params =
        new WindowManager.LayoutParams(
            -1,
            -1,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT);
    params.gravity = Gravity.TOP | Gravity.LEFT;
    try {
      wm.addView(drawing, params);
      annotations.add(drawing);
      long g = generation;
      main.postDelayed(
          () -> {
            if (g == generation && annotations.remove(drawing)) {
              try {
                wm.removeView(drawing);
              } catch (Exception ignored) {
              }
            }
          },
          ttl);
    } catch (Exception ignored) {
    }
  }

  static final class FocusSnapshot {
    String id, kind, digest;
    int start, end;
    Rect bounds = new Rect();

    FocusSnapshot(AccessibilityNodeInfo n) {
      id = n.getViewIdResourceName();
      kind = String.valueOf(n.getClassName());
      digest = TextEdit.fingerprint(String.valueOf(n.getText() == null ? "" : n.getText()));
      start = n.getTextSelectionStart();
      end = n.getTextSelectionEnd();
      n.getBoundsInScreen(bounds);
      if (!n.isEditable() || n.isPassword() || start < 0 || end < start)
        throw new IllegalArgumentException("Focus an editable field first");
    }

    boolean matches(AccessibilityNodeInfo n) {
      Rect current = new Rect();
      n.getBoundsInScreen(current);
      return Objects.equals(id, n.getViewIdResourceName())
          && kind.equals(String.valueOf(n.getClassName()))
          && bounds.equals(current)
          && start == n.getTextSelectionStart()
          && end == n.getTextSelectionEnd()
          && digest.equals(
              TextEdit.fingerprint(String.valueOf(n.getText() == null ? "" : n.getText())));
    }
  }

  FocusSnapshot focusSnapshot() {
    AccessibilityNodeInfo root = getRootInActiveWindow(),
        node = root == null ? null : root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
    try {
      if (node == null) throw new IllegalArgumentException("Focus an editable field first");
      return new FocusSnapshot(node);
    } finally {
      if (node != null) node.recycle();
      if (root != null) root.recycle();
    }
  }

  Rect controlsBounds() {
    if (overlay == null || overlay.getVisibility() != View.VISIBLE) return new Rect();
    int[] position = new int[2];
    overlay.getLocationOnScreen(position);
    return new Rect(
        position[0],
        position[1],
        position[0] + overlay.getWidth(),
        position[1] + overlay.getHeight());
  }

  void maskControls(Bitmap bitmap) {
    Rect bounds = controlsBounds();
    if (bounds.isEmpty()) return;
    Canvas canvas = new Canvas(bitmap);
    Paint paint = new Paint();
    paint.setColor(0xFF15171C);
    canvas.drawRect(bounds, paint);
  }

  boolean blockedByControls(float x, float y, int radius) {
    Rect r = controlsBounds();
    return !r.isEmpty()
        && ScreenCheck.overlaps((int) x, (int) y, radius, r.left, r.top, r.right, r.bottom);
  }

  boolean pathBlocked(Path path) {
    RectF bounds = new RectF();
    path.computeBounds(bounds, true);
    bounds.inset(-8, -8);
    Rect controls = controlsBounds();
    return !controls.isEmpty() && RectF.intersects(bounds, new RectF(controls));
  }

  void verifyAndPerform(
      Command command, Mapping mapping, String id, FocusSnapshot focus, long ticket) {
    if (!lease.valid(ticket)) return;
    checking = true;
    long g = generation;
    for (View annotation : annotations) annotation.setVisibility(View.INVISIBLE);
    main.postDelayed(
        () -> {
          if (g != generation || !lease.valid(ticket)) return;
          lastScreenshotAt = SystemClock.uptimeMillis();
          takeScreenshot(
              Display.DEFAULT_DISPLAY,
              getMainExecutor(),
              new TakeScreenshotCallback() {
                public void onFailure(int code) {
                  if (g != generation || !lease.valid(ticket)) return;
                  checking = false;
                  pause("Could not recheck target. Submit the task again.");
                }

                public void onSuccess(ScreenshotResult shot) {
                  HardwareBuffer buffer = shot.getHardwareBuffer();
                  Bitmap wrapped = null, software = null, scaled = null, before = null;
                  try {
                    if (g != generation || !lease.valid(ticket)) return;
                    checkMapping(mapping);
                    wrapped = Bitmap.wrapHardwareBuffer(buffer, shot.getColorSpace());
                    if (wrapped == null) throw new IllegalArgumentException("Missing frame");
                    software = wrapped.copy(Bitmap.Config.ARGB_8888, true);
                    maskControls(software);
                    scaled =
                        Bitmap.createScaledBitmap(software, mapping.width, mapping.height, true);
                    before = BitmapFactory.decodeByteArray(mapping.jpeg, 0, mapping.jpeg.length);
                    if (before == null)
                      throw new IllegalArgumentException("Missing reference frame");
                    if (!"press".equals(command.verb)) {
                      int count = mapping.width * mapping.height;
                      int[] original = new int[count], fresh = new int[count];
                      before.getPixels(
                          original, 0, mapping.width, 0, 0, mapping.width, mapping.height);
                      scaled.getPixels(
                          fresh, 0, mapping.width, 0, 0, mapping.width, mapping.height);
                      int px, py;
                      if (focus != null) {
                        px = focus.bounds.centerX() * mapping.width / mapping.screenW;
                        py = focus.bounds.centerY() * mapping.height / mapping.screenH;
                      } else {
                        px = (int) command.num(0);
                        py = (int) command.num(1);
                      }
                      if (!ScreenCheck.matches(
                          original, fresh, mapping.width, mapping.height, px, py, 24))
                        throw new IllegalArgumentException("Target changed");
                      if ("drag".equals(command.verb)
                          && !ScreenCheck.matches(
                              original,
                              fresh,
                              mapping.width,
                              mapping.height,
                              (int) command.num(2),
                              (int) command.num(3),
                              24)) throw new IllegalArgumentException("Drop target changed");
                    }
                    checkMapping(mapping);
                    if (lease.valid(ticket)) perform(command, mapping, id, focus);
                  } catch (Exception e) {
                    if (g == generation && lease.valid(ticket)) {
                      ack(id, false, "stale_target", null);
                      pause("Target changed. Submit the task again.");
                    }
                  } finally {
                    if (before != null) before.recycle();
                    if (scaled != null && scaled != software) scaled.recycle();
                    if (software != null) software.recycle();
                    if (wrapped != null) wrapped.recycle();
                    buffer.close();
                    if (g == generation && lease.valid(ticket)) {
                      checking = false;
                      for (View annotation : annotations) annotation.setVisibility(View.VISIBLE);
                      if (allowCapture) scheduleCapture(400);
                    }
                  }
                }
              });
        },
        Math.max(30, lastScreenshotAt + 400 - SystemClock.uptimeMillis()));
  }

  void clearAnnotations() {
    for (View v : new ArrayList<>(annotations)) {
      try {
        wm.removeView(v);
      } catch (Exception ignored) {
      }
    }
    annotations.clear();
  }

  void showInk(JSONObject data) {
    JSONObject q = data.optJSONObject("params");
    if (q == null) return;
    String shape = data.optString("shape");
    if ("clear".equals(shape)) {
      clearAnnotations();
      return;
    }
    String line = null;
    switch (shape) {
      case "rect":
      case "highlight":
        line =
            "highlight "
                + q.optDouble("x")
                + " "
                + q.optDouble("y")
                + " "
                + q.optDouble("w")
                + " "
                + q.optDouble("h");
        break;
      case "circle":
        if (q.has("r"))
          line = "circle " + q.optDouble("x") + " " + q.optDouble("y") + " " + q.optDouble("r");
        else
          line =
              "circle "
                  + (q.optDouble("x") + q.optDouble("w") / 2)
                  + " "
                  + (q.optDouble("y") + q.optDouble("h") / 2)
                  + " "
                  + q.optDouble("w") / 2;
        break;
      case "arrow":
        line =
            "arrow "
                + q.optDouble("x1")
                + " "
                + q.optDouble("y1")
                + " "
                + q.optDouble("x2")
                + " "
                + q.optDouble("y2");
        break;
      case "text":
      case "point":
        line = "point " + q.optDouble("x") + " " + q.optDouble("y");
        break;
    }
    if (line == null || frames.isEmpty()) return;
    try {
      int latest = seq;
      int color = 0xFFFF6233, background = 0xDD15171C;
      try {
        color = Color.parseColor(data.optString("color", "#ff6233"));
        background = Color.parseColor(q.optString("background", "#15171c"));
      } catch (IllegalArgumentException ignored) {
      }
      showHint(
          new Command(line),
          Wire.obj("frame_seq", latest),
          q.optString("label", q.optString("text", "")),
          "text".equals(shape),
          color,
          background,
          Math.max(500, Math.min(30000, data.optInt("ttl_ms", 5000))));
    } catch (Exception ignored) {
    }
  }

  void showCompact() {
    if (!running) return;
    removeOverlay();
    overlay = Ui.col(this);
    overlay.setPadding(Ui.dp(this, 10), Ui.dp(this, 6), Ui.dp(this, 10), Ui.dp(this, 6));
    overlay.setBackground(Ui.bg(0xFF15171C, 18, this));
    label = Ui.text(this, "Freefall  ·  " + status, 12, 0xFFFFFFFF, false);
    label.setMaxLines(2);
    label.setOnTouchListener(
        new View.OnTouchListener() {
          float startX, startY;
          int originalX, originalY;

          public boolean onTouch(View v, android.view.MotionEvent event) {
            WindowManager.LayoutParams p = (WindowManager.LayoutParams) overlay.getLayoutParams();
            if (event.getAction() == android.view.MotionEvent.ACTION_DOWN) {
              startX = event.getRawX();
              startY = event.getRawY();
              originalX = p.x;
              originalY = p.y;
              return true;
            }
            if (event.getAction() == android.view.MotionEvent.ACTION_MOVE) {
              p.x =
                  Math.max(
                      0,
                      Math.min(
                          getResources().getDisplayMetrics().widthPixels - overlay.getWidth(),
                          originalX - (int) (event.getRawX() - startX)));
              p.y =
                  Math.max(
                      Ui.dp(FreefallService.this, 24),
                      Math.min(
                          getResources().getDisplayMetrics().heightPixels
                              - overlay.getHeight()
                              - Ui.dp(FreefallService.this, 24),
                          originalY - (int) (event.getRawY() - startY)));
              controlX = p.x;
              controlY = p.y;
              wm.updateViewLayout(overlay, p);
              return true;
            }
            return true;
          }
        });
    overlay.addView(label);
    if (liveOn) {
      userSpeechView = Ui.text(this, "You: " + lastUserSpeech, 11, 0xFFFFB89F, false);
      userSpeechView.setMaxLines(2);
      userSpeechView.setVisibility(lastUserSpeech.isEmpty() ? View.GONE : View.VISIBLE);
      overlay.addView(userSpeechView);
    }
    replyView = Ui.text(this, lastReply, 12, 0xFFFFFFFF, false);
    replyView.setMaxLines(liveOn ? 3 : 4);
    replyView.setVisibility(lastReply.isEmpty() ? View.GONE : View.VISIBLE);
    overlay.addView(replyView);
    LinearLayout row = Ui.row(this);
    row.addView(
        Ui.button(
            this,
            "Ask",
            false,
            () -> {
              if (!liveOn) pause("Paused for your next request");
              Intent i =
                  new Intent(this, MainActivity.class)
                      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
              startActivity(i);
            }));
    if (liveOn) {
      row.addView(
          Ui.button(
              this,
              userPaused ? "Resume" : (micWanted ? "Mute" : "Listen"),
              false,
              () -> {
                if (userPaused) resumeLive();
                else setMicrophone(!micWanted);
              }));
    }
    row.addView(Ui.button(this, "Stop", true, () -> stop("Stopped")));
    overlay.addView(row);
    attachOverlay(true);
  }

  void attachOverlay(boolean small) {
    WindowManager.LayoutParams p =
        new WindowManager.LayoutParams(
            small
                ? Ui.dp(this, liveOn ? 300 : 220)
                : Math.min(
                    getResources().getDisplayMetrics().widthPixels - Ui.dp(this, 32),
                    Ui.dp(this, 400)),
            -2,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT);
    p.gravity = Gravity.BOTTOM | Gravity.RIGHT;
    p.x =
        controlX < 0
            ? Ui.dp(this, 12)
            : Math.min(
                controlX, Math.max(0, getResources().getDisplayMetrics().widthPixels - p.width));
    p.y = controlY < 0 ? Ui.dp(this, 26) : controlY;
    try {
      wm.addView(overlay, p);
    } catch (Exception e) {
      stop("Cannot show session controls");
    }
  }

  void removeOverlay() {
    label = null;
    replyView = null;
    userSpeechView = null;
    if (overlay != null) {
      try {
        wm.removeView(overlay);
      } catch (Exception ignored) {
      }
      overlay = null;
    }
  }
}
