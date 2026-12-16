package dev.freefall.android;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.os.*;
import android.provider.Settings;
import android.speech.*;
import android.view.*;
import android.widget.*;
import java.lang.ref.WeakReference;
import java.text.SimpleDateFormat;
import java.util.*;
import org.json.*;

public final class MainActivity extends Activity implements RecognitionListener {
  static WeakReference<MainActivity> current = new WeakReference<>(null);
  LinearLayout shell, content, nav;
  int tab = 0;
  String mode = "dry-run";
  boolean useLive = true;
  Button microphoneButton;
  EditText task;
  TextView status;
  SpeechRecognizer speech;
  boolean listening = false;
  final Handler main = new Handler();
  int demoVersion = 0;

  static void refreshCurrent() {
    MainActivity a = current.get();
    if (a != null) a.runOnUiThread(a::refresh);
  }

  static void backgroundForLive() {
    MainActivity a = current.get();
    if (a != null)
      a.main.post(
          () -> {
            if (!a.isFinishing()
                && FreefallService.instance != null
                && FreefallService.instance.liveRequested) a.moveTaskToBack(true);
          });
  }

  @Override
  public void onCreate(Bundle b) {
    super.onCreate(b);
    current = new WeakReference<>(this);
    useLive = Store.p(this).getBoolean("use_live", true);
    if (FreefallService.instance != null && FreefallService.instance.running)
      useLive = FreefallService.instance.liveRequested;
    if (FreefallService.instance != null && FreefallService.instance.running)
      mode = FreefallService.instance.mode;
    getWindow().setStatusBarColor(Ui.BG);
    getWindow().setNavigationBarColor(Color.WHITE);
    build();
  }

  @Override
  protected void onResume() {
    super.onResume();
    current = new WeakReference<>(this);
    refresh();
  }

  @Override
  protected void onPause() {
    if (speech != null && listening) {
      speech.cancel();
      listening = false;
    }
    super.onPause();
  }

  @Override
  protected void onDestroy() {
    demoVersion++;
    if (speech != null) speech.destroy();
    if (current.get() == this) current.clear();
    super.onDestroy();
  }

  void build() {
    shell = Ui.col(this);
    shell.setBackgroundColor(Ui.BG);
    shell.setFitsSystemWindows(true);
    shell.setOnApplyWindowInsetsListener(
        (v, in) -> {
          v.setPadding(
              in.getSystemWindowInsetLeft(),
              in.getSystemWindowInsetTop(),
              in.getSystemWindowInsetRight(),
              in.getSystemWindowInsetBottom());
          return in.consumeSystemWindowInsets();
        });
    setContentView(shell);
    ScrollView scroll = new ScrollView(this);
    scroll.setFillViewport(true);
    content = Ui.col(this);
    Ui.pad(content, 22);
    scroll.addView(content);
    shell.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
    nav = Ui.row(this);
    nav.setBackgroundColor(Color.WHITE);
    Ui.pad(nav, 10);
    shell.addView(nav);
    for (int i = 0; i < 3; i++) {
      final int t = i;
      TextView b =
          Ui.text(
              this,
              new String[] {"◉  Assistant", "≡  Activity", "⚙  Settings"}[i],
              13,
              tab == i ? Ui.ORANGE : Ui.MUTED,
              tab == i);
      b.setGravity(Gravity.CENTER);
      b.setPadding(0, Ui.dp(this, 14), 0, Ui.dp(this, 14));
      b.setOnClickListener(
          v -> {
            tab = t;
            build();
          });
      nav.addView(b, new LinearLayout.LayoutParams(0, -2, 1));
    }
    if (tab == 0) home();
    else if (tab == 1) history("");
    else settings();
  }

  void title(String eyebrow, String heading) {
    content.addView(Ui.text(this, eyebrow.toUpperCase(Locale.ROOT), 11, Ui.ORANGE, true));
    Ui.gap(content, 8);
    content.addView(Ui.text(this, heading, 29, Ui.INK, true));
    Ui.gap(content, 22);
  }

  void home() {
    LinearLayout header = Ui.row(this);
    ImageView logo = new ImageView(this);
    logo.setImageResource(dev.freefall.android.R.drawable.ic_freefall);
    header.addView(logo, new LinearLayout.LayoutParams(Ui.dp(this, 28), Ui.dp(this, 28)));
    TextView name = Ui.text(this, "  freefall", 23, Ui.INK, true);
    header.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
    TextView badge = Ui.text(this, "ANDROID  /  01", 10, Ui.MUTED, true);
    header.addView(badge);
    content.addView(header);
    Ui.gap(content, 30);
    content.addView(Ui.text(this, "A little help.\nA lot less tapping.", 34, Ui.INK, true));
    Ui.gap(content, 10);
    content.addView(Ui.text(this, "Your voice. Your screen. Your agent.", 15, Ui.MUTED, false));
    Ui.gap(content, 22);
    LinearLayout art = Ui.col(this);
    GradientDrawableCompat.paint(art, this);
    DropView drop = new DropView(this);
    art.addView(drop, new LinearLayout.LayoutParams(-1, Ui.dp(this, 172)));
    TextView artLabel = Ui.text(this, "Talk, it clicks.", 17, Ui.INK, true);
    artLabel.setGravity(Gravity.CENTER);
    art.addView(artLabel);
    TextView artSub =
        Ui.text(this, "A familiar framework. A new place to land.", 11, Ui.MUTED, false);
    artSub.setGravity(Gravity.CENTER);
    art.addView(artSub);
    Ui.gap(art, 20);
    content.addView(art);
    Ui.gap(content, 20);
    LinearLayout session = Ui.card(this);
    LinearLayout sr = Ui.row(this);
    sr.addView(
        Ui.text(this, "YOUR SESSION", 10, Ui.MUTED, true), new LinearLayout.LayoutParams(0, -2, 1));
    status = Ui.text(this, "", 11, Ui.ORANGE, true);
    sr.addView(status);
    session.addView(sr);
    Switch live = new Switch(this);
    live.setText("Live voice + screen");
    live.setTextSize(15);
    live.setChecked(useLive);
    live.setEnabled(FreefallService.instance == null || !FreefallService.instance.running);
    live.setOnCheckedChangeListener(
        (button, checked) -> {
          useLive = checked;
          Store.p(this).edit().putBoolean("use_live", checked).apply();
          build();
        });
    session.addView(live);
    session.addView(
        Ui.text(
            this,
            useLive
                ? "Keep watching and listening across apps. Speak to act; no Send needed."
                : "One task at a time. Speak or type, then Send.",
            12,
            Ui.MUTED,
            false));
    Ui.gap(session, 12);
    LinearLayout modes = Ui.row(this);
    String[] labels = {"Dry-run", "Guide", "Drive"}, values = {"dry-run", "guide", "drive"};
    for (int i = 0; i < 3; i++) {
      String val = values[i];
      Button b =
          Ui.button(
              this,
              labels[i],
              mode.equals(val),
              () -> {
                if (FreefallService.instance != null && FreefallService.instance.running) {
                  toast("Stop the session to change mode");
                  return;
                }
                mode = val;
                build();
              });
      modes.addView(b, new LinearLayout.LayoutParams(0, Ui.dp(this, 44), 1));
    }
    session.addView(modes);
    Ui.gap(session, 10);
    session.addView(
        Ui.text(
            this,
            "dry-run".equals(mode)
                ? "See the plan. No taps or typing."
                : "guide".equals(mode)
                    ? "Get spoken guidance. You stay in control."
                    : (useLive
                        ? "Reviewed low-risk actions run. Sensitive or uncertain steps ask first."
                        : "Every tap, swipe and text entry asks first."),
            12,
            Ui.MUTED,
            false));
    Ui.gap(session, 14);
    FreefallService s = FreefallService.instance;
    session.addView(
        Ui.button(
            this,
            s != null && s.running
                ? "Stop session"
                : (useLive ? "Start Live session" : "Start task session"),
            true,
            () -> {
              FreefallService service = FreefallService.instance;
              if (service != null && service.running) {
                service.stop("Stopped");
                build();
                return;
              }
              consentStart();
            }));
    content.addView(session);
    Ui.gap(content, 16);
    LinearLayout ask = Ui.card(this);
    ask.addView(Ui.text(this, "What can I help you do?", 16, Ui.INK, true));
    task = new EditText(this);
    task.setHint("e.g. Show me where to change Wi-Fi");
    task.setTextSize(14);
    task.setTextColor(Ui.INK);
    task.setMinLines(2);
    task.setMaxLines(4);
    task.setBackgroundColor(Color.TRANSPARENT);
    ask.addView(task, new LinearLayout.LayoutParams(-1, -2));
    LinearLayout actions = Ui.row(this);
    Button mic = Ui.button(this, useLive ? "Microphone" : "●  Talk", false, this::voice);
    microphoneButton = mic;
    Button send = Ui.button(this, "Send  ↗", true, this::submit);
    actions.addView(mic, new LinearLayout.LayoutParams(0, -2, 1));
    actions.addView(send, new LinearLayout.LayoutParams(0, -2, 1));
    ask.addView(actions);
    Ui.gap(ask, 10);
    ask.addView(
        Ui.text(
            this,
            useLive
                ? "Type here while Live listens. Text joins the same conversation."
                : "After sending, switch to the app you want help with.",
            11,
            Ui.MUTED,
            false));
    content.addView(ask);
    Ui.gap(content, 18);
    TextView demo = Ui.text(this, "Explore a dry-run demo  →", 14, Ui.ORANGE, true);
    demo.setPadding(0, Ui.dp(this, 12), 0, Ui.dp(this, 12));
    demo.setOnClickListener(v -> demo());
    content.addView(demo);
    TextView privacy =
        Ui.text(
            this,
            useLive
                ? "Live shares your screen and microphone while enabled, including between"
                    + " requests. Mute, pause or stop at any time."
                : "Screen sharing starts only for a task you submit. Stop ends sharing.",
            11,
            Ui.MUTED,
            false);
    content.addView(privacy);
    Ui.gap(content, 10);
    refresh();
  }

  void refresh() {
    if (status == null) return;
    FreefallService s = FreefallService.instance;
    String v =
        s != null && s.running
            ? (s.wire != null && s.wire.ready ? "●  Connected" : "◌  Connecting")
            : "○  Offline";
    status.setText(v);
    if (microphoneButton != null && s != null && s.liveOn)
      microphoneButton.setText(
          s.userPaused ? "Resume Live" : (s.micWanted ? "Mute microphone" : "Listen"));
  }

  void consentStart() {
    if (FreefallService.instance == null) {
      new AlertDialog.Builder(this)
          .setTitle("Connect screen access")
          .setMessage(
              "Freefall uses Android Accessibility to capture screen images and perform actions"
                  + " during tasks you start. Images go to your configured Freefall brain and its"
                  + " model provider. Password screens pause sharing. Enable Freefall in"
                  + " Accessibility, then return here.")
          .setNegativeButton("Cancel", null)
          .setPositiveButton(
              "Open Accessibility",
              (d, w) -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)))
          .show();
      return;
    }
    if (useLive
        && checkSelfPermission(Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED) {
      requestPermissions(
          Build.VERSION.SDK_INT >= 33
              ? new String[] {
                Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS
              }
              : new String[] {Manifest.permission.RECORD_AUDIO},
          31);
      return;
    }
    String extra =
        "drive".equals(mode)
            ? (useLive
                ? " Drive can tap, swipe and edit across apps. The brain reviews actions; sensitive"
                    + " or uncertain steps need approval."
                : " Drive can tap, swipe and edit across apps; every action requires Allow once.")
            : " This mode does not tap or type.";
    new AlertDialog.Builder(this)
        .setTitle("Start " + mode + " session?")
        .setMessage(
            (useLive
                    ? "Live streams screen images and microphone audio, even between requests,"
                        + " to:\n"
                    : "Task screenshots will be sent to:\n")
                + Store.url(this)
                + "\nand the AI provider configured there."
                + extra
                + "\n\nOnly use a brain you trust. Stop ends sharing.")
        .setNegativeButton("Cancel", null)
        .setPositiveButton(
            "Start",
            (d, w) -> {
              FreefallService owner = FreefallService.instance;
              owner.startSession(mode, useLive);
              if (useLive && owner.running) {
                try {
                  startForegroundService(new Intent(this, LiveAudioService.class));
                } catch (RuntimeException e) {
                  owner.stop(
                      "Cannot start microphone service. Start Live while the app is visible.");
                  toast("Could not start the microphone");
                }
              }
              build();
            })
        .show();
  }

  void submit() {
    String text = task == null ? "" : task.getText().toString().trim();
    if (text.isEmpty()) {
      toast("Type or speak a task first");
      return;
    }
    FreefallService s = FreefallService.instance;
    if (s == null || s.wire == null || !s.wire.ready) {
      toast("Start a connected session first");
      return;
    }
    if (listening && speech != null) {
      speech.cancel();
      listening = false;
    }
    s.submit(text);
    ((android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE))
        .hideSoftInputFromWindow(task.getWindowToken(), 0);
    moveTaskToBack(true);
  }

  void settings() {
    title("Make it yours", "Settings");
    LinearLayout connection = Ui.card(this);
    connection.addView(Ui.text(this, "Freefall brain", 18, Ui.INK, true));
    Ui.gap(connection, 8);
    connection.addView(
        Ui.text(
            this,
            "Reuse the original Python planner, model adapters and safety gate.",
            13,
            Ui.MUTED,
            false));
    Ui.gap(connection, 14);
    connection.addView(Ui.text(this, "WEBSOCKET ENDPOINT", 10, Ui.MUTED, true));
    EditText url = new EditText(this);
    url.setSingleLine(true);
    url.setTextSize(13);
    url.setInputType(
        android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_URI);
    url.setText(Store.url(this));
    connection.addView(url);
    Ui.gap(connection, 12);
    connection.addView(Ui.text(this, "PAIRING TOKEN", 10, Ui.MUTED, true));
    EditText pairing = new EditText(this);
    pairing.setSingleLine(true);
    pairing.setTextSize(13);
    pairing.setInputType(
        android.text.InputType.TYPE_CLASS_TEXT
            | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
    pairing.setHint(
        Store.p(this).contains("pairing")
            ? "Saved securely · leave blank to keep"
            : "Required for remote brains");
    connection.addView(pairing);
    connection.addView(
        Ui.text(
            this,
            "Stored encrypted with Android Keystore. Never included in the URL or activity log.",
            11,
            Ui.MUTED,
            false));
    Ui.gap(connection, 12);
    connection.addView(
        Ui.button(
            this,
            "Save connection",
            true,
            () -> {
              try {
                Wire.valid(url.getText().toString());
                String value = pairing.getText().toString();
                String endpoint = url.getText().toString().trim();
                if (!value.isEmpty()) TokenVault.save(this, value, endpoint);
                else if (!endpoint.equals(Store.url(this))) TokenVault.save(this, "");
                pairing.setText("");
                if (FreefallService.instance != null)
                  FreefallService.instance.stop("Connection changed");
                Store.p(this).edit().putString("url", url.getText().toString().trim()).apply();
                toast("Connection saved");
              } catch (Exception e) {
                toast(e.getMessage());
              }
            }));
    Ui.gap(connection, 10);
    connection.addView(
        Ui.button(
            this,
            "Clear pairing token",
            false,
            () -> {
              try {
                if (FreefallService.instance != null)
                  FreefallService.instance.stop("Pairing changed");
                TokenVault.save(this, "");
                pairing.setHint("Required for remote brains");
                toast("Pairing token removed");
              } catch (Exception e) {
                toast("Could not clear pairing token");
              }
            }));
    Ui.gap(connection, 10);
    connection.addView(
        Ui.text(
            this,
            "USB: adb reverse tcp:8765 tcp:8765\n"
                + "Emulator: ws://10.0.2.2:8765/v1/session\n"
                + "Remote: use a trusted wss:// endpoint.",
            11,
            Ui.MUTED,
            false));
    content.addView(connection);
    Ui.gap(content, 16);
    LinearLayout models = Ui.card(this);
    models.addView(Ui.text(this, "Any model. Your choice.", 18, Ui.INK, true));
    Ui.gap(models, 10);
    models.addView(
        Ui.text(
            this,
            "OpenAI  ·  Anthropic  ·  Gemini\nOpenRouter  ·  Ollama  ·  LM Studio",
            14,
            Ui.INK,
            false));
    Ui.gap(models, 10);
    FreefallService s = FreefallService.instance;
    models.addView(
        Ui.text(
            this,
            "Connected provider: " + (s == null ? "Offline" : s.provider),
            12,
            Ui.ORANGE,
            true));
    Ui.gap(models, 10);
    models.addView(
        Ui.text(
            this,
            "Select the provider and configure its key on your brain host. Keys never need to be"
                + " entered into this app.",
            12,
            Ui.MUTED,
            false));
    Ui.gap(models, 12);
    models.addView(Ui.text(this, "LIVE PROVIDER (optional)", 10, Ui.MUTED, true));
    EditText liveProvider = new EditText(this);
    liveProvider.setSingleLine(true);
    liveProvider.setTextSize(13);
    liveProvider.setHint("Use the brain's configured Live model");
    liveProvider.setText(Store.p(this).getString("live_provider", ""));
    models.addView(liveProvider);
    models.addView(
        Ui.text(
            this,
            "Live requires Gemini Live or OpenAI Realtime (experimental Qwen also exists upstream)."
                + " Standard image models remain available to the planner.",
            11,
            Ui.MUTED,
            false));
    models.addView(
        Ui.button(
            this,
            "Save Live model",
            false,
            () -> {
              String spec = liveProvider.getText().toString().trim();
              if (spec.length() > 160
                  || spec.contains(" ")
                  || spec.contains("/") && spec.contains("://")) {
                toast("Use vendor:model, without a URL or key");
                return;
              }
              Store.p(this).edit().putString("live_provider", spec).apply();
              toast("Saved for the next Live session");
            }));
    content.addView(models);
    Ui.gap(content, 16);
    LinearLayout access = Ui.card(this);
    access.addView(Ui.text(this, "Permissions & voice", 18, Ui.INK, true));
    Ui.gap(access, 10);
    access.addView(
        Ui.text(
            this,
            FreefallService.instance == null
                ? "Screen access: Not connected"
                : "Screen access: Connected",
            13,
            Ui.MUTED,
            false));
    access.addView(
        Ui.button(
            this,
            "Accessibility settings",
            false,
            () -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))));
    Switch voice = new Switch(this);
    voice.setText("Speak assistant replies");
    voice.setTextSize(14);
    voice.setChecked(Store.p(this).getBoolean("speak", true));
    voice.setOnCheckedChangeListener((b, c) -> Store.p(this).edit().putBoolean("speak", c).apply());
    access.addView(voice);
    Ui.gap(access, 8);
    access.addView(
        Ui.text(
            this,
            "Speech recognition uses your device's speech service, which may process audio online."
                + " Microphone access is requested only when you tap Talk.",
            11,
            Ui.MUTED,
            false));
    content.addView(access);
    Ui.gap(content, 16);
    content.addView(
        Ui.button(
            this,
            "Delete local activity",
            false,
            () ->
                new AlertDialog.Builder(this)
                    .setTitle("Delete activity?")
                    .setMessage(
                        "This deletes the activity stored on this phone. Logs kept by your brain"
                            + " host are separate.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton(
                        "Delete",
                        (d, w) -> {
                          Store.p(this).edit().remove("history").apply();
                          toast("Local activity deleted");
                        })
                    .show()));
    Ui.gap(content, 22);
    content.addView(
        Ui.text(
            this,
            "Freefall for Android · 0.3.0\n"
                + "Based on Freefall by its contributors · MIT License\n"
                + "Independent Android client. English interface.",
            11,
            Ui.MUTED,
            false));
  }

  void history(String filter) {
    title("Your flight log", "Activity");
    EditText search = new EditText(this);
    search.setHint("Search activity");
    search.setTextSize(14);
    content.addView(search);
    LinearLayout results = Ui.col(this);
    content.addView(results);
    renderHistory(results, filter);
    search.addTextChangedListener(
        new android.text.TextWatcher() {
          public void beforeTextChanged(CharSequence s, int st, int c, int a) {}

          public void onTextChanged(CharSequence s, int st, int b, int c) {
            renderHistory(results, s.toString());
          }

          public void afterTextChanged(android.text.Editable e) {}
        });
  }

  void renderHistory(LinearLayout results, String query) {
    results.removeAllViews();
    JSONArray h = Store.history(this);
    int count = 0;
    for (int i = 0; i < h.length(); i++) {
      JSONObject j = h.optJSONObject(i);
      if (j == null
          || !j.toString().toLowerCase(Locale.ROOT).contains(query.toLowerCase(Locale.ROOT)))
        continue;
      Ui.gap(results, 12);
      LinearLayout c = Ui.card(this);
      String time =
          new SimpleDateFormat("MMM d · HH:mm", Locale.ENGLISH).format(new Date(j.optLong("time")));
      c.addView(Ui.text(this, j.optString("kind") + "  ·  " + time, 11, Ui.ORANGE, true));
      Ui.gap(c, 8);
      TextView text = Ui.text(this, j.optString("text"), 14, Ui.INK, false);
      text.setTextIsSelectable(true);
      c.addView(text);
      results.addView(c);
      count++;
    }
    if (count == 0) {
      Ui.gap(results, 28);
      results.addView(Ui.text(this, "Nothing here yet.", 20, Ui.INK, true));
      results.addView(Ui.text(this, "Your tasks and steps will appear here.", 14, Ui.MUTED, false));
    }
  }

  void demo() {
    FreefallService s = FreefallService.instance;
    if (s != null && s.running) {
      toast("Stop the session before opening the demo");
      return;
    }
    new AlertDialog.Builder(this)
        .setTitle("Try a safe landing")
        .setMessage(
            "This is a scripted local preview of the Freefall workflow. It sends no screen images,"
                + " uses no model and performs no device actions.")
        .setNegativeButton("Cancel", null)
        .setPositiveButton(
            "Run demo",
            (d, w) -> {
              int v = ++demoVersion;
              String[] steps = {
                "Task: Find Wi-Fi settings",
                "Observe: Example Android settings screen",
                "Plan: click 180 320",
                "Dry-run: tap planned; nothing executed",
                "Done: Example complete"
              };
              for (int i = 0; i < steps.length; i++) {
                String step = steps[i];
                main.postDelayed(
                    () -> {
                      if (v == demoVersion) {
                        Store.record(this, "Demo", step);
                        if (tab == 1) build();
                        toast(step);
                      }
                    },
                    i * 800L);
              }
              tab = 1;
              build();
            })
        .show();
  }

  void voice() {
    FreefallService liveOwner = FreefallService.instance;
    if (liveOwner != null && liveOwner.liveOn) {
      if (liveOwner.userPaused) liveOwner.resumeLive();
      else liveOwner.setMicrophone(!liveOwner.micWanted);
      return;
    }
    if (useLive) {
      toast("Start Live first; it listens without a Send button");
      return;
    }
    if (listening) {
      speech.stopListening();
      return;
    }
    if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
        != PackageManager.PERMISSION_GRANTED) {
      requestPermissions(new String[] {Manifest.permission.RECORD_AUDIO}, 21);
      return;
    }
    if (!SpeechRecognizer.isRecognitionAvailable(this)) {
      toast("No speech recognition service. Use the text field.");
      return;
    }
    if (speech == null) {
      speech = SpeechRecognizer.createSpeechRecognizer(this);
      speech.setRecognitionListener(this);
    }
    Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
    i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
    i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US");
    i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
    listening = true;
    speech.startListening(i);
    toast("Listening… Tap Talk again to finish.");
  }

  @Override
  public void onRequestPermissionsResult(int r, String[] p, int[] g) {
    super.onRequestPermissionsResult(r, p, g);
    if (r == 31) {
      if (g.length > 0 && g[0] == PackageManager.PERMISSION_GRANTED) consentStart();
      else
        toast("Microphone permission is needed for Live voice. Task mode still supports typing.");
      return;
    }
    if (r == 21 && g.length > 0 && g[0] == PackageManager.PERMISSION_GRANTED) voice();
  }

  public void onReadyForSpeech(Bundle b) {}

  public void onBeginningOfSpeech() {}

  public void onRmsChanged(float f) {}

  public void onBufferReceived(byte[] b) {}

  public void onEndOfSpeech() {
    listening = false;
  }

  public void onError(int e) {
    listening = false;
    toast("Speech unavailable (" + e + "). Try again or type.");
  }

  public void onResults(Bundle b) {
    listening = false;
    transcript(b);
  }

  public void onPartialResults(Bundle b) {
    transcript(b);
  }

  public void onEvent(int e, Bundle b) {}

  void transcript(Bundle b) {
    ArrayList<String> a = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
    if (a != null && !a.isEmpty() && task != null) task.setText(a.get(0));
  }

  void toast(String s) {
    Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
  }

  static final class GradientDrawableCompat {
    static void paint(View v, Context c) {
      android.graphics.drawable.GradientDrawable g =
          new android.graphics.drawable.GradientDrawable(
              android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
              new int[] {0xFFFCE4D7, 0xFFFAEEE7, 0xFFF3E9E2});
      g.setCornerRadius(Ui.dp(c, 24));
      v.setBackground(g);
    }
  }

  static final class DropView extends View {
    Paint p = new Paint(3);

    DropView(Context c) {
      super(c);
      setContentDescription("The orange Freefall companion, ready to help");
    }

    protected void onDraw(Canvas c) {
      float cx = getWidth() / 2f, cy = getHeight() / 2f, sz = Ui.dp(getContext(), 47);
      p.setColor(0x16E34A1C);
      c.drawOval(cx - sz, cy + sz * .85f, cx + sz, cy + sz * 1.1f, p);
      Path path = new Path();
      path.moveTo(cx, cy - sz);
      path.cubicTo(cx - sz * 1.8f, cy + sz * .45f, cx - sz * .8f, cy + sz * 1.1f, cx, cy + sz);
      path.cubicTo(cx + sz * .8f, cy + sz * 1.1f, cx + sz * 1.8f, cy + sz * .45f, cx, cy - sz);
      p.setShader(
          new LinearGradient(
              cx - sz,
              cy - sz,
              cx + sz,
              cy + sz,
              new int[] {0xFFFFA16B, 0xFFFF6233, 0xFFE34A1C},
              null,
              Shader.TileMode.CLAMP));
      c.drawPath(path, p);
      p.setShader(null);
      p.setColor(Color.WHITE);
      c.drawCircle(cx - sz * .28f, cy + sz * .3f, sz * .075f, p);
      c.drawCircle(cx + sz * .28f, cy + sz * .3f, sz * .075f, p);
      p.setStyle(Paint.Style.STROKE);
      p.setStrokeWidth(Ui.dp(getContext(), 3));
      p.setStrokeCap(Paint.Cap.ROUND);
      c.drawArc(cx - sz * .22f, cy + sz * .35f, cx + sz * .22f, cy + sz * .67f, 5, 170, false, p);
      p.setStyle(Paint.Style.FILL);
    }
  }
}
