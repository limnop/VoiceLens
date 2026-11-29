package com.voicelens;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Base64;
import android.util.Log;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.ByteString;

final class QwenSpeech implements AutoCloseable {
    interface Listener {
        void onPlaying();
        void onFinished(boolean failed);
    }

    private static final String MODEL = "qwen3-tts-flash-realtime";
    private static final String TAG = "VoiceLensSpeech";
    private static final int SAMPLE_RATE = 24_000;
    private static final long IDLE_TIMEOUT_MS = 25_000;
    private static final long DRAIN_TIMEOUT_MS = 4_000;
    private static final int PCM_FRAME_BYTES = 2;
    private static final int START_BUFFER_FRAMES = SAMPLE_RATE * 160 / 1000;
    private static final int TAIL_PADDING_FRAMES = SAMPLE_RATE * 600 / 1000;

    private final OkHttpClient client = new OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .followRedirects(false)
            .pingInterval(15, TimeUnit.SECONDS)
            .build();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Listener listener;
    private Job current;

    QwenSpeech(Listener listener) {
        this.listener = listener;
    }

    void read(String text, String host, String key, QwenSettings.Voice voice) {
        cancel();
        Request request = new Request.Builder()
                .url("wss://" + host + "/api-ws/v1/realtime?model=" + MODEL)
                .header("Authorization", "Bearer " + key)
                .build();
        Job job = new Job(text, request, voice);
        current = job;
        try {
            job.connectNext();
        } catch (IOException | RuntimeException error) {
            cancel();
            listener.onFinished(true);
        }
    }

    void cancel() {
        if (current == null) return;
        Job job = current;
        current = null;
        job.cancel();
        Log.d(TAG, "Speech cancelled");
    }

    @Override public void close() {
        cancel();
        client.dispatcher().executorService().shutdown();
        client.connectionPool().evictAll();
    }

    private enum Phase { CONNECTING, CONFIGURING, STREAMING }

    private final class Job extends WebSocketListener {
        private final Request request;
        private final QwenSettings.Voice voice;
        private final SpeechSegments segments;
        private final Runnable timeout = () -> {
            if (current == this) {
                Log.w(TAG, "Speech stream timed out");
                QwenSpeech.this.cancel();
                listener.onFinished(true);
            }
        };
        private volatile WebSocket socket;
        private volatile boolean cancelled;
        // Serialized by the job monitor. The main thread can cancel a socket without waiting for audio.
        private AudioTrack track;
        private long framesWritten;
        private long framesAtCommit;
        private boolean playing;
        private String segment;
        private int completedSegments;
        private Phase phase;
        private boolean finished;

        Job(String text, Request request, QwenSettings.Voice voice) {
            this.request = request;
            this.voice = voice;
            segments = new SpeechSegments(text, voice.rate());
        }

        synchronized void connectNext() throws IOException {
            if (cancelled) {
                complete(false);
                return;
            }
            segment = segments.next();
            if (segment == null) {
                if (framesWritten == 0) throw new IOException("No completed audio");
                drainPlayback();
                complete(false);
                return;
            }
            phase = Phase.CONNECTING;
            framesAtCommit = framesWritten;
            socket = client.newWebSocket(request, this);
            if (cancelled) socket.cancel();
            resetTimeout();
        }

        private void resetTimeout() {
            main.removeCallbacks(timeout);
            if (!cancelled) main.postDelayed(timeout, IDLE_TIMEOUT_MS);
        }

        void cancel() {
            cancelled = true;
            main.removeCallbacks(timeout);
            WebSocket activeSocket = socket;
            if (activeSocket != null) activeSocket.cancel();
        }

        @Override public synchronized void onMessage(WebSocket webSocket, String message) {
            if (webSocket != socket || cancelled || finished) return;
            resetTimeout();
            try {
                JSONObject event = new JSONObject(message);
                switch (event.getString("type")) {
                    case "session.created":
                        requirePhase(Phase.CONNECTING);
                        phase = Phase.CONFIGURING;
                        JSONObject configuration = new JSONObject()
                                .put("voice", voice.name())
                                .put("language_type", "Auto")
                                .put("speech_rate", voice.rate())
                                .put("pitch_rate", voice.pitch())
                                .put("volume", voice.volume())
                                .put("mode", "commit")
                                .put("response_format", "pcm")
                                .put("sample_rate", SAMPLE_RATE);
                        send(webSocket, "session.update", new JSONObject().put("session", configuration));
                        break;
                    case "session.updated":
                        requirePhase(Phase.CONFIGURING);
                        phase = Phase.STREAMING;
                        send(webSocket, "input_text_buffer.append", new JSONObject().put("text", segment));
                        send(webSocket, "input_text_buffer.commit", new JSONObject());
                        break;
                    case "response.audio.delta":
                        requirePhase(Phase.STREAMING);
                        play(Base64.decode(event.getString("delta"), Base64.DEFAULT));
                        break;
                    case "response.done":
                        requirePhase(Phase.STREAMING);
                        if (!"completed".equals(event.getJSONObject("response").getString("status"))
                                || (framesWritten == framesAtCommit
                                && segment.codePoints().anyMatch(Character::isLetterOrDigit))) {
                            throw new IOException("Synthesis did not complete");
                        }
                        // response.done acknowledges the audio. The session close handshake must not
                        // discard PCM that Android has already queued.
                        webSocket.send(new JSONObject().put("type", "session.finish")
                                .put("event_id", UUID.randomUUID().toString()).toString());
                        completedSegments++;
                        webSocket.close(1000, null);
                        connectNext();
                        break;
                    case "error":
                        throw new IOException("Qwen rejected the request");
                    default:
                        break;
                }
                if (cancelled) complete(false);
            } catch (IOException | JSONException | RuntimeException error) {
                complete(!cancelled);
                webSocket.cancel();
            }
        }

        @Override public synchronized void onMessage(WebSocket webSocket, ByteString bytes) {
            if (webSocket != socket || finished) return;
            complete(!cancelled);
            webSocket.cancel();
        }

        @Override public synchronized void onFailure(WebSocket webSocket, Throwable error, Response response) {
            if (webSocket == socket) complete(!cancelled);
        }

        @Override public synchronized void onClosing(WebSocket webSocket, int code, String reason) {
            if (webSocket == socket) complete(!cancelled);
            webSocket.close(1000, null);
        }

        private void requirePhase(Phase expected) throws IOException {
            if (phase != expected) throw new IOException("Out-of-order speech event");
        }

        private void send(WebSocket webSocket, String type, JSONObject body)
                throws IOException, JSONException {
            if (cancelled || !webSocket.send(body.put("type", type)
                    .put("event_id", UUID.randomUUID().toString()).toString())) {
                throw new IOException("Could not send WebSocket event");
            }
        }

        private void play(byte[] audio) throws IOException {
            if (audio.length == 0 || cancelled) return;
            if (audio.length % PCM_FRAME_BYTES != 0) throw new IOException("Incomplete PCM frame");
            if (track == null) {
                int channels = AudioFormat.CHANNEL_OUT_MONO;
                int format = AudioFormat.ENCODING_PCM_16BIT;
                int buffer = AudioTrack.getMinBufferSize(SAMPLE_RATE, channels, format);
                if (buffer <= 0) throw new IOException("PCM output unavailable");
                track = new AudioTrack.Builder()
                        .setAudioAttributes(new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                        .setAudioFormat(new AudioFormat.Builder().setSampleRate(SAMPLE_RATE)
                                .setChannelMask(channels).setEncoding(format).build())
                        .setBufferSizeInBytes(Math.max(buffer, SAMPLE_RATE / 2 * PCM_FRAME_BYTES))
                        .setTransferMode(AudioTrack.MODE_STREAM)
                        .build();
                if (Build.VERSION.SDK_INT >= 31) {
                    track.setStartThresholdInFrames(START_BUFFER_FRAMES);
                }
            }
            int offset = 0;
            long stalledSince = SystemClock.elapsedRealtime();
            while (offset < audio.length && !cancelled) {
                int written = track.write(audio, offset, audio.length - offset, AudioTrack.WRITE_NON_BLOCKING);
                if (written < 0) throw new IOException("PCM output failed");
                if (written == 0) {
                    if (SystemClock.elapsedRealtime() - stalledSince >= DRAIN_TIMEOUT_MS) {
                        throw new IOException("PCM output stalled");
                    }
                    SystemClock.sleep(10);
                } else {
                    offset += written;
                    framesWritten += written / PCM_FRAME_BYTES;
                    if (!playing && framesWritten >= START_BUFFER_FRAMES && !cancelled) {
                        track.play();
                        playing = true;
                        main.post(() -> {
                            if (current == this) listener.onPlaying();
                        });
                    }
                    stalledSince = SystemClock.elapsedRealtime();
                }
            }
        }

        private void drainPlayback() throws IOException {
            // Let the audio mixer continue past the last speech sample before releasing the track.
            play(new byte[TAIL_PADDING_FRAMES * PCM_FRAME_BYTES]);
            long deadline = SystemClock.elapsedRealtime() + DRAIN_TIMEOUT_MS;
            while (!cancelled && Integer.toUnsignedLong(track.getPlaybackHeadPosition()) < framesWritten) {
                if (SystemClock.elapsedRealtime() >= deadline) throw new IOException("PCM output stalled");
                SystemClock.sleep(10);
            }
        }

        private void complete(boolean failed) {
            if (finished) return;
            finished = true;
            main.removeCallbacks(timeout);
            if (track != null) {
                track.release();
                track = null;
            }
            if (!cancelled) {
                Log.d(TAG, "Speech " + (failed ? "failed" : "finished")
                        + " after " + completedSegments + " segments");
            }
            main.post(() -> {
                if (current != this) return;
                current = null;
                listener.onFinished(failed);
            });
        }
    }
}
