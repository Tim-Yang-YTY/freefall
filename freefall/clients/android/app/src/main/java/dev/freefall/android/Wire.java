package dev.freefall.android;

import java.net.*;
import java.nio.*;
import org.java_websocket.client.WebSocketClient;
import org.java_websocket.handshake.ServerHandshake;
import org.json.*;

final class Wire extends WebSocketClient {
  interface Listener {
    void event(String type, JSONObject data);

    void failure(String reason);

    default void audio(byte[] pcm) {}
  }

  final Listener listener;
  final long epoch = android.os.SystemClock.elapsedRealtime();
  String session;
  boolean ready;
  final java.util.concurrent.atomic.AtomicInteger audioSeq =
      new java.util.concurrent.atomic.AtomicInteger();

  Wire(String url, Listener l) throws Exception {
    this(url, "", l);
  }

  Wire(String url, String token, Listener l) throws Exception {
    super(valid(url));
    if (!token.isEmpty()) {
      if (token.length() < 32 || !token.matches("[!-~]+"))
        throw new IllegalArgumentException("Invalid pairing token");
      addHeader("Authorization", "Bearer " + token);
    }
    listener = l;
    setConnectionLostTimeout(20);
    if ("wss".equals(getURI().getScheme()))
      setSocketFactory(javax.net.ssl.SSLSocketFactory.getDefault());
  }

  static URI valid(String raw) throws Exception {
    URI u = new URI(raw.trim());
    String h = u.getHost();
    boolean local = "127.0.0.1".equals(h) || "localhost".equals(h) || "10.0.2.2".equals(h);
    if (h == null
        || u.getUserInfo() != null
        || u.getFragment() != null
        || u.getQuery() != null
        || !"/v1/session".equals(u.getPath())
        || !("wss".equals(u.getScheme()) || ("ws".equals(u.getScheme()) && local)))
      throw new IllegalArgumentException(
          "Use wss:// for remote brains, or ws://127.0.0.1:8765/v1/session with adb reverse.");
    return u;
  }

  double now() {
    return (android.os.SystemClock.elapsedRealtime() - epoch) / 1000.0;
  }

  static JSONObject obj(Object... kv) {
    JSONObject j = new JSONObject();
    try {
      for (int i = 0; i < kv.length; i += 2) j.put((String) kv[i], kv[i + 1]);
    } catch (JSONException e) {
      throw new IllegalArgumentException(e);
    }
    return j;
  }

  void event(String type, JSONObject data) {
    if (!isOpen()) return;
    send(
        obj(
                "type",
                type,
                "id",
                java.util.UUID.randomUUID().toString(),
                "session",
                session == null ? JSONObject.NULL : session,
                "ts",
                now(),
                "data",
                data)
            .toString());
  }

  void frame(byte[] jpg, int seq, int w, int h) {

    ByteBuffer b = ByteBuffer.allocate(13 + jpg.length).order(ByteOrder.BIG_ENDIAN);
    b.put((byte) 1).putDouble(now()).putInt(seq).put(jpg);
    send(b.array());
    event("media.frame.meta", obj("seq", seq, "width", w, "height", h, "display", 0, "scale", 1));
  }

  long queuedBytes() {
    // The pinned Java-WebSocket exposes its pending queue. Bound stale media
    // instead of letting a slow connection accumulate seconds of speech.
    org.java_websocket.WebSocket connection = getConnection();
    long size = 0;
    if (connection instanceof org.java_websocket.WebSocketImpl) {
      for (ByteBuffer b : ((org.java_websocket.WebSocketImpl) connection).outQueue) {
        size += b.remaining();
        if (size > 96000) break;
      }
    }
    return size;
  }

  boolean audio(byte[] pcm) {
    if (!ready
        || !isOpen()
        || pcm.length == 0
        || pcm.length % 2 != 0
        || pcm.length > 9600
        || queuedBytes() > 12000) return false;
    ByteBuffer b = ByteBuffer.allocate(13 + pcm.length).order(ByteOrder.BIG_ENDIAN);
    b.put((byte) 2).putDouble(now()).putInt(audioSeq.incrementAndGet()).put(pcm);
    send(b.array());
    return true;
  }

  public void onMessage(ByteBuffer raw) {
    try {
      ByteBuffer b = raw.slice().order(ByteOrder.BIG_ENDIAN);
      if (b.remaining() < 13 || b.get() != 3) return;
      double time = b.getDouble();
      int seq = b.getInt();
      if (!Double.isFinite(time)
          || time < 0
          || b.remaining() % 2 != 0
          || b.remaining() > 24000 * 2 * 5) return;
      byte[] pcm = new byte[b.remaining()];
      b.get(pcm);
      listener.audio(pcm);
    } catch (Exception e) {
      listener.failure("Invalid voice output");
    }
  }

  public void onOpen(ServerHandshake h) {
    listener.event("transport.open", obj());
  }

  public void onMessage(String s) {
    try {
      JSONObject j = new JSONObject(s);
      String t = j.getString("type");
      JSONObject d = j.getJSONObject("data");
      if ("session.created".equals(t)) {
        session = d.getString("session");
        ready = true;
      }
      listener.event(t, d);
    } catch (Exception e) {
      listener.failure("Invalid brain response");
    }
  }

  public void onClose(int code, String reason, boolean remote) {
    ready = false;
    listener.failure("Brain disconnected (" + code + ")");
  }

  public void onError(Exception e) {
    listener.failure("Cannot connect to brain. Check the endpoint and server.");
  }
}
