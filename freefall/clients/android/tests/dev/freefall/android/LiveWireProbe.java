package dev.freefall.android;

import java.nio.file.*;
import java.util.concurrent.*;
import org.json.*;

/** JVM test of the exact Android wire class, not a simulation of the microphone driver. */
public final class LiveWireProbe implements Wire.Listener {
  Wire wire;
  byte[] jpeg, changed;
  CountDownLatch done = new CountDownLatch(1);
  volatile boolean actionWhileSpeaking, heardAudio, note, correction, failed;
  volatile int packets, stage, seq = 1;
  String error;

  public void failure(String message) {
    if (done.getCount() > 0) {
      error = message;
      failed = true;
      done.countDown();
    }
  }

  public void audio(byte[] pcm) {
    heardAudio = pcm.length > 0;
    check();
  }

  void check() {
    if (actionWhileSpeaking && heardAudio && note && correction && packets >= 35) done.countDown();
  }

  public void event(String type, JSONObject data) {
    try {
      switch (type) {
        case "transport.open":
          wire.event(
              "session.create",
              Wire.obj(
                  "client",
                  "Freefall.Android/0.3",
                  "mode",
                  "dry-run",
                  "modes",
                  new JSONArray().put("dry-run"),
                  "capabilities",
                  new JSONArray().put("live").put("ax.query").put("voice.out"),
                  "capture",
                  "screen",
                  "confirmations",
                  true));
          break;
        case "session.created":
          wire.frame(jpeg, seq, 400, 800);
          wire.event("live.start", Wire.obj());
          break;
        case "live.state":
          if (data.optBoolean("on")) {
            new Thread(
                    () -> {
                      byte[] pcm = new byte[1920];
                      for (int i = 0; i < pcm.length; i += 2) {
                        short v = (short) (Math.sin(i * .09) * 10000);
                        pcm[i] = (byte) v;
                        pcm[i + 1] = (byte) (v >> 8);
                      }
                      while (done.getCount() > 0) {
                        if (wire.audio(pcm)) packets++;
                        check();
                        try {
                          Thread.sleep(40);
                        } catch (InterruptedException e) {
                          return;
                        }
                      }
                    },
                    "test-continuous-microphone")
                .start();
          }
          break;
        case "computer.commands":
          JSONArray commands = data.getJSONArray("cmds"), results = new JSONArray();
          boolean clicked = false;
          for (int i = 0; i < commands.length(); i++) {
            JSONObject item = commands.getJSONObject(i);
            Command c = new Command(item.getString("line"));
            if ("click".equals(c.verb) && stage == 0) {
              actionWhileSpeaking = packets > 0;
              clicked = true;
            }
            results.put(
                Wire.obj(
                    "cmd_id",
                    item.getString("cmd_id"),
                    "ok",
                    true,
                    "at",
                    wire.now(),
                    "observed",
                    Wire.obj("via", "dry-run")));
          }
          wire.event("computer.command.results", Wire.obj("results", results));
          if (clicked) {
            stage = 1;
            wire.event(
                "computer.input.nack",
                Wire.obj(
                    "scope",
                    "user-input",
                    "cmd_ids",
                    new JSONArray(),
                    "released",
                    new JSONArray()));
          }
          break;
        case "computer.label.updated":
          if (stage == 1 && "Paused".equals(data.optString("label"))) {
            stage = 2;
            wire.frame(changed, ++seq, 400, 800);
            wire.event(
                "input.text.append",
                Wire.obj("text", "Keep the current screen and highlight the Example button"));
          }
          break;
        case "ax.query":
          wire.event(
              "ax.result",
              Wire.obj(
                  "query_id",
                  data.getString("query_id"),
                  "app",
                  "dev.example",
                  "frame",
                  new JSONArray().put(400).put(800),
                  "windows",
                  new JSONArray().put(new JSONArray().put(0).put(0).put(400).put(800)),
                  "elements",
                  new JSONArray()
                      .put(
                          Wire.obj(
                              "role",
                              "AXButton",
                              "title",
                              "Example button",
                              "enabled",
                              true,
                              "x",
                              80,
                              "y",
                              180,
                              "w",
                              80,
                              "h",
                              40))));
          break;
        case "ink.draw":
          if ("text".equals(data.optString("shape"))) note = true;
          check();
          break;
        case "live.transcript":
          if ("agent".equals(data.optString("role")) && data.optBoolean("final")) {
            correction = data.optString("text").contains("same Live session");
            check();
          }
          break;
        case "error":
          failure(data.toString());
          break;
      }
    } catch (Exception e) {
      failure(e.toString());
    }
  }

  public static void main(String[] args) throws Exception {
    LiveWireProbe p = new LiveWireProbe();
    p.jpeg = Files.readAllBytes(Paths.get(args[1]));
    p.changed = Files.readAllBytes(Paths.get(args[3]));
    p.wire = new Wire(args[0], args[2], p);
    p.wire.connect();
    if (!p.done.await(15, TimeUnit.SECONDS)) {
      p.wire.close();
      throw new AssertionError(
          "Live timeout: action="
              + p.actionWhileSpeaking
              + " audio="
              + p.heardAudio
              + " note="
              + p.note
              + " correction="
              + p.correction
              + " packets="
              + p.packets);
    }
    if (p.failed) throw new AssertionError(p.error);
    p.wire.event(
        "computer.input.nack",
        Wire.obj("scope", "escape", "cmd_ids", new JSONArray(), "released", new JSONArray()));
    p.wire.closeBlocking();
    System.out.println(
        "PASS: ongoing PCM + screen, action before speech end, voice output, native tree query,"
            + " annotation and in-session correction");
  }
}
