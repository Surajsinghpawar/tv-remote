package com.bravia.remote.tv;

import android.annotation.SuppressLint;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Hold-to-Talk microphone streamer for Google TV Remote Protocol v2
 * (8 kHz, 16-bit PCM mono streamed in 8-20 KB chunks).
 */
public final class VoiceMicHelper {
    private static final int SAMPLE_RATE = 8000;
    private final AtomicBoolean recording = new AtomicBoolean(false);
    private Thread worker;
    private int currentSessionId = -1;

    @SuppressLint("MissingPermission")
    public void start(TvRemoteClient client, Runnable onStarted, Runnable onError) {
        if (client == null || !client.isConnected() || recording.get()) return;
        client.beginVoiceSearch(sessionId -> {
            currentSessionId = sessionId;
            if (!recording.compareAndSet(false, true)) return;
            worker = new Thread(() -> {
                AudioRecord ar = null;
                try {
                    int minBuf = AudioRecord.getMinBufferSize(
                            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
                    int bufSize = Math.max(minBuf, 16 * 1024);
                    ar = new AudioRecord(
                            MediaRecorder.AudioSource.MIC,
                            SAMPLE_RATE,
                            AudioFormat.CHANNEL_IN_MONO,
                            AudioFormat.ENCODING_PCM_16BIT,
                            bufSize);
                    if (ar.getState() != AudioRecord.STATE_INITIALIZED) {
                        onError.run();
                        return;
                    }
                    ar.startRecording();
                    onStarted.run();
                    byte[] chunk = new byte[8 * 1024];
                    while (recording.get()) {
                        int n = ar.read(chunk, 0, chunk.length);
                        if (n > 0) {
                            byte[] out = new byte[n];
                            System.arraycopy(chunk, 0, out, 0, n);
                            client.sendVoiceChunk(sessionId, out);
                        }
                    }
                } catch (Exception e) {
                    onError.run();
                } finally {
                    recording.set(false);
                    if (ar != null) {
                        try { ar.stop(); } catch (Exception ignored) {}
                        try { ar.release(); } catch (Exception ignored) {}
                    }
                    client.endVoiceSearch(currentSessionId);
                    currentSessionId = -1;
                }
            }, "tv-voice-mic");
            worker.setDaemon(true);
            worker.start();
        });
    }

    public void stop(TvRemoteClient client) {
        recording.set(false);
        if (client != null && currentSessionId >= 0) {
            client.endVoiceSearch(currentSessionId);
            currentSessionId = -1;
        }
    }

    public boolean isRecording() {
        return recording.get();
    }
}
