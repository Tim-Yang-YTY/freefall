package dev.freefall.android;

import java.nio.file.*;
import java.util.concurrent.*;
import org.json.*;

public final class WireProbe implements Wire.Listener {
  Wire wire;
  byte[] jpeg;
  CountDownLatch done = new CountDownLatch(1);
  String error;
  int steps = 0;

  public void event(String type, JSONObject d) {
    switch (type) {
      case "transport.open":
        wire.event(
            "session.create",
            Wire.obj(
                "client",
                "Freefall.Android/0.1",
                "mode",
                "dry-run",
                "modes",
                new JSONArray().put("dry-run"),
                "capabilities",
                new JSONArray(),
                "capture",
                "screen",
                "confirmations",
                true));
        break;
      case "session.created":
        wire.frame(jpeg, 1, 400, 800);
        wire.event("input.text.append", Wire.obj("text", "Preview an Android tap"));
        break;
      case "computer.commands":
        JSONArray cmds = d.optJSONArray("cmds");
        JSONArray results = new JSONArray();
        for (int i = 0; i < cmds.length(); i++) {
          JSONObject c = cmds.optJSONObject(i);
          new Command(c.optString("line"));
          steps++;
          results.put(
              Wire.obj(
                  "cmd_id",
                  c.optString("cmd_id"),
                  "ok",
                  true,
                  "at",
                  wire.now(),
                  "observed",
                  Wire.obj("via", "dry-run")));
        }
        wire.event("computer.command.results", Wire.obj("results", results));
        break;
      case "task.updated":
        if ("done".equals(d.optString("state"))) done.countDown();
        break;
      case "error":
        error = d.toString();
        done.countDown();
        break;
    }
  }

  public void failure(String s) {
    if (done.getCount() > 0) {
      error = s;
      done.countDown();
    }
  }

  public static void main(String[] args) throws Exception {
    WireProbe p = new WireProbe();
    p.jpeg = Files.readAllBytes(Paths.get(args[1]));
    p.wire = new Wire(args[0], args.length > 2 ? args[2] : "", p);
    p.wire.connect();
    if (!p.done.await(15, TimeUnit.SECONDS)) {
      p.wire.close();
      throw new AssertionError("Timed out");
    }
    if (p.error != null) throw new AssertionError(p.error);
    if (p.steps < 1) throw new AssertionError("No commands");
    p.wire.event(
        "computer.input.nack",
        Wire.obj("scope", "escape", "cmd_ids", new JSONArray(), "released", new JSONArray()));
    p.wire.closeBlocking();
    System.out.println(
        "PASS: Java Android transport → Python brain → dry-run acknowledgements ("
            + p.steps
            + " steps)");
  }
}
