package dev.freefall.android;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.media.*;
import android.media.audiofx.*;
import android.os.*;
import java.util.concurrent.*;

/** Foreground microphone ownership is established while MainActivity is visible. */
public final class LiveAudioService extends Service {
  static LiveAudioService instance;
  static final String TOGGLE = "dev.freefall.MIC", STOP = "dev.freefall.STOP";
  static final int ID = 71;
  volatile long captureToken;
  volatile AudioRecord recorder;
  volatile boolean recording, closed;
  final BlockingQueue<byte[]> output = new ArrayBlockingQueue<>(32);
  final Object soundLock = new Object();
  volatile long outputEpoch;
  AudioTrack track;
  Thread playback;

  @Override
  public void onCreate() {
    super.onCreate();
    instance = this;
    NotificationManager n = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
    n.createNotificationChannel(
        new NotificationChannel(
            "freefall-live", "Freefall Live", NotificationManager.IMPORTANCE_LOW));
    try {
      startForeground(ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
    } catch (RuntimeException e) {
      FreefallService owner = FreefallService.instance;
      if (owner != null) owner.stop("Microphone permission or foreground service unavailable");
      stopSelf();
      return;
    }
    MainActivity.backgroundForLive();
    playback = new Thread(this::playbackLoop, "freefall-voice-out");
    playback.start();
  }

  Notification notification() {
    FreefallService owner = FreefallService.instance;
    boolean listening = owner != null && owner.micWanted && !owner.userPaused;
    PendingIntent open =
        PendingIntent.getActivity(
            this,
            1,
            new Intent(this, MainActivity.class),
            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    PendingIntent mic =
        PendingIntent.getService(
            this,
            2,
            new Intent(this, LiveAudioService.class).setAction(TOGGLE),
            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    PendingIntent stop =
        PendingIntent.getService(
            this,
            3,
            new Intent(this, LiveAudioService.class).setAction(STOP),
            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    return new Notification.Builder(this, "freefall-live")
        .setSmallIcon(dev.freefall.android.R.drawable.ic_freefall)
        .setContentTitle("Freefall Live")
        .setContentText(
            listening
                ? (owner != null && owner.liveOn
                    ? "Microphone on · screen session active"
                    : "Connecting · microphone enabled")
                : "Microphone off · tap to return")
        .setContentIntent(open)
        .setOngoing(true)
        .addAction(
            new Notification.Action.Builder(null, listening ? "Mute" : "Listen", mic).build())
        .addAction(new Notification.Action.Builder(null, "Stop session", stop).build())
        .build();
  }

  void updateNotification() {
    if (closed) return;
    ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(ID, notification());
  }

  @Override
  public int onStartCommand(Intent i, int flags, int startId) {
    FreefallService owner = FreefallService.instance;
    if (owner == null || !owner.running) {
      stopSelf();
      return START_NOT_STICKY;
    }
    if (i != null && STOP.equals(i.getAction())) {
      owner.stop("Stopped");
      return START_NOT_STICKY;
    }
    if (i != null && TOGGLE.equals(i.getAction())) {
      if (owner.userPaused) owner.resumeLive();
      else owner.setMicrophone(!owner.micWanted);
    }
    if (owner.liveOn && owner.micWanted && !owner.userPaused) startRecording();
    updateNotification();
    return START_NOT_STICKY;
  }

  synchronized void startRecording() {
    if (recording || closed) return;
    FreefallService owner = FreefallService.instance;
    if (owner == null || !owner.liveOn || !owner.micWanted || owner.userPaused) return;
    AudioRecord input = null;
    int chosen = 24000;
    for (int rate : new int[] {24000, 48000}) {
      try {
        int min =
            AudioRecord.getMinBufferSize(
                rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (min <= 0) continue;
        input =
            new AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
                .setAudioFormat(
                    new AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(rate)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .build())
                .setBufferSizeInBytes(Math.max(min, rate / 5 * 2))
                .build();
        if (input.getState() == AudioRecord.STATE_INITIALIZED) {
          chosen = rate;
          break;
        }
        input.release();
        input = null;
      } catch (RuntimeException e) {
        if (input != null) input.release();
        input = null;
      }
    }
    if (input == null) {
      owner.audioFailure("This device could not open the microphone");
      return;
    }
    final AudioRecord source = input;
    final int rate = chosen;
    final long token = ++captureToken, generation = owner.generation;
    recording = true;
    recorder = source;
    new Thread(
            () -> {
              AcousticEchoCanceler echo = null;
              NoiseSuppressor noise = null;
              try {
                if (!recording || token != captureToken || closed) return;
                if (AcousticEchoCanceler.isAvailable()) {
                  echo = AcousticEchoCanceler.create(source.getAudioSessionId());
                  if (echo != null) echo.setEnabled(true);
                }
                if (NoiseSuppressor.isAvailable()) {
                  noise = NoiseSuppressor.create(source.getAudioSessionId());
                  if (noise != null) noise.setEnabled(true);
                }
                Pcm24 converter = new Pcm24(rate);
                short[] samples = new short[rate / 25];
                source.startRecording();
                if (source.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING)
                  throw new IllegalStateException();
                while (recording && token == captureToken && !closed) {
                  int count = source.read(samples, 0, samples.length, AudioRecord.READ_BLOCKING);
                  if (count < 0) throw new IllegalStateException();
                  if (count > 0)
                    owner.acceptPcm(
                        converter.convert(samples, count),
                        SystemClock.elapsedRealtime(),
                        generation,
                        this,
                        token);
                }
              } catch (RuntimeException e) {
                if (token == captureToken && !closed)
                  owner.audioFailure("Microphone stopped. Resume from the app.");
              } finally {
                try {
                  source.stop();
                } catch (RuntimeException ignored) {
                }
                if (echo != null) echo.release();
                if (noise != null) noise.release();
                source.release();
                if (token == captureToken) {
                  recording = false;
                  recorder = null;
                }
              }
            },
            "freefall-microphone")
        .start();
    updateNotification();
  }

  synchronized void stopRecording() {
    recording = false;
    captureToken++;
    AudioRecord r = recorder;
    recorder = null;
    if (r != null)
      try {
        r.stop();
      } catch (RuntimeException ignored) {
      }
    updateNotification();
  }

  boolean current(long token) {
    return !closed && recording && token == captureToken;
  }

  void voice(byte[] pcm) {
    if (!closed && !output.offer(pcm.clone())) flushVoice();
  }

  void flushVoice() {
    outputEpoch++;
    output.clear();
    synchronized (soundLock) {
      if (track != null)
        try {
          track.pause();
          track.flush();
        } catch (RuntimeException ignored) {
        }
    }
  }

  void playbackLoop() {
    try {
      while (!closed) {
        byte[] pcm = output.poll(200, TimeUnit.MILLISECONDS);
        if (pcm == null) continue;
        long epoch = outputEpoch;
        int offset = 0;
        while (offset < pcm.length && !closed && epoch == outputEpoch) {
          int written = 0;
          synchronized (soundLock) {
            if (epoch != outputEpoch) break;
            if (track == null) {
              int min =
                  AudioTrack.getMinBufferSize(
                      24000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
              track =
                  new AudioTrack.Builder()
                      .setAudioAttributes(
                          new AudioAttributes.Builder()
                              .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                              .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                              .build())
                      .setAudioFormat(
                          new AudioFormat.Builder()
                              .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                              .setSampleRate(24000)
                              .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                              .build())
                      .setTransferMode(AudioTrack.MODE_STREAM)
                      .setBufferSizeInBytes(Math.max(min, 4800))
                      .build();
            }
            if (track.getPlayState() != AudioTrack.PLAYSTATE_PLAYING) track.play();
            written =
                track.write(
                    pcm,
                    offset,
                    Math.min(1920, pcm.length - offset),
                    AudioTrack.WRITE_NON_BLOCKING);
          }
          if (written < 0) break;
          offset += written;
          if (written == 0) Thread.sleep(5);
        }
      }
    } catch (InterruptedException ignored) {
    } catch (RuntimeException e) {
      FreefallService owner = FreefallService.instance;
      if (owner != null) owner.audioFailure("Voice playback unavailable");
    } finally {
      synchronized (soundLock) {
        if (track != null) {
          track.release();
          track = null;
        }
      }
    }
  }

  @Override
  public void onDestroy() {
    closed = true;
    stopForeground(STOP_FOREGROUND_REMOVE);
    stopRecording();
    flushVoice();
    if (playback != null) playback.interrupt();
    if (instance == this) instance = null;
    super.onDestroy();
  }

  @Override
  public IBinder onBind(Intent i) {
    return null;
  }
}
