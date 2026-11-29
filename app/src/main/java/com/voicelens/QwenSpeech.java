package com.voicelens;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Base64;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.text.BreakIterator;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;

final class QwenSpeech implements AutoCloseable {
    private static final String MODEL = "qwen3-tts-flash-realtime";
    private static final int SAMPLE_RATE = 24_000;
    private static final int MAX_TEXT_PER_COMMIT = 500;
    private static final long IDLE_TIMEOUT_MS = 25_000;
    private static final long DRAIN_TIMEOUT_MS = 4_000;
    private static final int PCM_FRAME_BYTES = 2;

    private final OkHttpClient client = new OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .followRedirects(false)
            .pingInterval(15, TimeUnit.SECONDS)
            .build();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable onError;
    private Session current;

    QwenSpeech(Runnable onError) {
        this.onError = onError;
    }

    void read(String text, String host, String key) {
        cancelCurrent();
        Request request = new Request.Builder()
                .url("wss://" + host + "/api-ws/v1/realtime?model=" + MODEL)
                .header("Authorization", "Bearer " + key)
                .build();
        Session session = new Session(text);
        current = session;
        session.socket = client.newWebSocket(request, session);
        session.resetTimeout();
    }

    private void cancelCurrent() {
        if (current == null) return;
        Session session = current;
        current = null;
        session.cancel();
    }

    @Override public void close() {
        cancelCurrent();
        client.dispatcher().executorService().shutdown();
        client.connectionPool().evictAll();
    }

    private final class Session extends WebSocketListener {
        private final String text;
        private final BreakIterator boundaries = BreakIterator.getSentenceInstance(Locale.ROOT);
        private final Runnable timeout = () -> {
            if (current == this) {
                cancelCurrent();
                onError.run();
            }
        };
        private WebSocket socket;
        private volatile boolean cancelled;
        // Synchronized callbacks serialize writes and cleanup, including failures from the writer.
        private AudioTrack track;
        private long framesWritten;
        private long framesAtCommit;
        private int inputOffset;
        private boolean finishing;
        private boolean finished;

        Session(String text) {
            this.text = text;
            boundaries.setText(text);
        }

        void resetTimeout() {
            main.removeCallbacks(timeout);
            if (!cancelled) main.postDelayed(timeout, IDLE_TIMEOUT_MS);
        }

        void cancel() {
            cancelled = true;
            main.removeCallbacks(timeout);
            socket.cancel();
        }

        @Override public synchronized void onMessage(WebSocket webSocket, String message) {
            if (cancelled || finished) return;
            resetTimeout();
            try {
                JSONObject event = new JSONObject(message);
                switch (event.getString("type")) {
                    case "session.created":
                        JSONObject configuration = new JSONObject()
                                .put("voice", "Cherry")
                                .put("language_type", "Auto")
                                .put("mode", "commit")
                                .put("response_format", "pcm")
                                .put("sample_rate", SAMPLE_RATE);
                        send(webSocket, "session.update", new JSONObject().put("session", configuration));
                        break;
                    case "session.updated":
                        sendNextText(webSocket);
                        break;
                    case "response.audio.delta":
                        play(Base64.decode(event.getString("delta"), Base64.DEFAULT));
                        break;
                    case "response.done":
                        if (!"completed".equals(event.getJSONObject("response").getString("status"))
                                || framesWritten == framesAtCommit) {
                            throw new IOException("Synthesis did not complete");
                        }
                        sendNextText(webSocket);
                        break;
                    case "session.finished":
                        if (!finishing || framesWritten == 0) throw new IOException("No completed audio");
                        drainPlayback();
                        complete(false);
                        webSocket.close(1000, null);
                        break;
                    case "error":
                        throw new IOException("Qwen rejected the request");
                    default:
                        break;
                }
                if (cancelled) complete(false);
            } catch (IOException | JSONException | RuntimeException error) {
                complete(true);
                webSocket.cancel();
            }
        }

        @Override public synchronized void onFailure(WebSocket webSocket, Throwable error, Response response) {
            complete(true);
        }

        @Override public synchronized void onClosing(WebSocket webSocket, int code, String reason) {
            complete(true);
            webSocket.close(1000, null);
        }

        private void sendNextText(WebSocket webSocket) throws IOException, JSONException {
            if (finishing) throw new IOException("Unexpected response after finishing");
            int end = Math.min(inputOffset + MAX_TEXT_PER_COMMIT, text.length());
            if (end < text.length()) {
                int sentenceEnd = boundaries.preceding(end + 1);
                if (sentenceEnd > inputOffset) {
                    end = sentenceEnd;
                } else if (Character.isHighSurrogate(text.charAt(end - 1))) {
                    end--;
                }
            }

            while (inputOffset < text.length()) {
                String part = text.substring(inputOffset, end);
                inputOffset = end;
                if (!part.trim().isEmpty()) {
                    framesAtCommit = framesWritten;
                    send(webSocket, "input_text_buffer.append", new JSONObject().put("text", part));
                    send(webSocket, "input_text_buffer.commit", new JSONObject());
                    return;
                }
                end = Math.min(inputOffset + MAX_TEXT_PER_COMMIT, text.length());
                if (end < text.length() && Character.isHighSurrogate(text.charAt(end - 1))) end--;
            }
            finishing = true;
            send(webSocket, "session.finish", new JSONObject());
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
                        .setBufferSizeInBytes(Math.max(buffer, SAMPLE_RATE / 5 * PCM_FRAME_BYTES))
                        .setTransferMode(AudioTrack.MODE_STREAM)
                        .build();
                if (Build.VERSION.SDK_INT >= 31) track.setStartThresholdInFrames(1);
                track.play();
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
                    stalledSince = SystemClock.elapsedRealtime();
                }
            }
        }

        private void drainPlayback() throws IOException {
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
            main.post(() -> {
                if (current != this) return;
                current = null;
                if (failed) onError.run();
            });
        }
    }
}
