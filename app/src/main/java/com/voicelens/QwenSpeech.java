package com.voicelens;

import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioRouting;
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
import java.util.Collections;
import java.util.List;
import java.util.Set;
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
        void onHeadphoneRoute(Set<Integer> devices);
        void onHeadphonesLost();
        void onFinished(boolean failed);
    }

    private static final String MODEL = "qwen3-tts-flash-realtime";
    private static final String TAG = "VoiceLensSpeech";
    private static final int SAMPLE_RATE = 24_000;
    private static final long IDLE_TIMEOUT_MS = 25_000;
    private static final long DRAIN_TIMEOUT_MS = 4_000;
    private static final int PCM_FRAME_BYTES = 2;
    private static final int START_BUFFER_FRAMES = SAMPLE_RATE * 160 / 1000;
    private static final long ROUTE_TIMEOUT_MS = 350;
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
    private final HeadphoneOutput output;
    private Job current;

    QwenSpeech(HeadphoneOutput output, Listener listener) {
        this.output = output;
        this.listener = listener;
    }

    void read(String text, String host, String key, QwenSettings.Voice voice,
              Set<Integer> expectedHeadphones, boolean strict) {
        cancel();
        Request request = new Request.Builder()
                .url("wss://" + host + "/api-ws/v1/realtime?model=" + MODEL)
                .header("Authorization", "Bearer " + key)
                .build();
        Job job = new Job(text, request, voice, expectedHeadphones, strict);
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
        private final Set<Integer> expectedHeadphones;
        private final boolean strict;
        private final Object trackLock = new Object();
        private final AudioRouting.OnRoutingChangedListener routeChanged = this::onRoutingChanged;
        private final Runnable timeout = () -> {
            if (current == this) {
                Log.w(TAG, "Speech stream timed out");
                QwenSpeech.this.cancel();
                listener.onFinished(true);
            }
        };
        private volatile WebSocket socket;
        private volatile boolean cancelled;
        // PCM writes and sleeps must never hold the lock long enough to delay cancellation.
        private AudioTrack track;
        private Set<Integer> routedHeadphones = Collections.emptySet();
        private long framesWritten;
        private long framesAtCommit;
        private int primingFrames;
        private boolean playing;
        private String segment;
        private int completedSegments;
        private Phase phase;
        private boolean finished;

        Job(String text, Request request, QwenSettings.Voice voice, Set<Integer> expectedHeadphones, boolean strict) {
            this.request = request;
            this.voice = voice;
            this.expectedHeadphones = expectedHeadphones;
            this.strict = strict;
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
            synchronized (trackLock) {
                cancelled = true;
                releaseTrack(true);
            }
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
            if (!ensureTrack()) return;
            int offset = 0;
            long stalledSince = SystemClock.elapsedRealtime();
            while (offset < audio.length && !cancelled) {
                int written;
                synchronized (trackLock) {
                    if (cancelled) return;
                    written = track.write(audio, offset, audio.length - offset, AudioTrack.WRITE_NON_BLOCKING);
                    if (written > 0) {
                        offset += written;
                        framesWritten += written / PCM_FRAME_BYTES;
                        if (!playing && framesWritten >= START_BUFFER_FRAMES) {
                            track.play();
                            publishHeadphoneRoute(output.headphoneIds(output.routed(track), strict, true));
                            notifyPlaying();
                        }
                    }
                }
                if (written < 0) throw new IOException("PCM output failed");
                if (written == 0) {
                    if (SystemClock.elapsedRealtime() - stalledSince >= DRAIN_TIMEOUT_MS) {
                        throw new IOException("PCM output stalled");
                    }
                    SystemClock.sleep(10);
                } else {
                    stalledSince = SystemClock.elapsedRealtime();
                }
            }
        }

        private boolean ensureTrack() throws IOException {
            synchronized (trackLock) {
                if (cancelled) return false;
                if (track != null) return true;
            }

            int channels = AudioFormat.CHANNEL_OUT_MONO;
            int format = AudioFormat.ENCODING_PCM_16BIT;
            int buffer = AudioTrack.getMinBufferSize(SAMPLE_RATE, channels, format);
            if (buffer <= 0) throw new IOException("PCM output unavailable");
            AudioTrack created = new AudioTrack.Builder()
                    .setAudioAttributes(HeadphoneOutput.SPEECH)
                    .setAudioFormat(new AudioFormat.Builder().setSampleRate(SAMPLE_RATE)
                            .setChannelMask(channels).setEncoding(format).build())
                    .setBufferSizeInBytes(Math.max(buffer, SAMPLE_RATE / 2 * PCM_FRAME_BYTES))
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build();
            synchronized (trackLock) {
                if (cancelled) {
                    created.release();
                    return false;
                }
                track = created;
                if (Build.VERSION.SDK_INT >= 31) track.setStartThresholdInFrames(START_BUFFER_FRAMES);
                track.addOnRoutingChangedListener(routeChanged, main);
                if (expectedHeadphones.isEmpty()) return true;

                // Android only reports the actual route once the track is running. Prime with silence.
                byte[] silence = new byte[START_BUFFER_FRAMES * PCM_FRAME_BYTES];
                int written = track.write(silence, 0, silence.length, AudioTrack.WRITE_NON_BLOCKING);
                if (written != silence.length) throw new IOException("Could not prime PCM output");
                primingFrames = START_BUFFER_FRAMES;
                track.play();
            }
            long deadline = SystemClock.elapsedRealtime() + ROUTE_TIMEOUT_MS;
            while (!cancelled) {
                synchronized (trackLock) {
                    if (cancelled) return false;
                    List<AudioDeviceInfo> devices = output.routed(track);
                    if (!devices.isEmpty()) {
                        Set<Integer> headphones = output.headphoneIds(devices, strict, true);
                        if (!headphones.isEmpty() && expectedHeadphones.containsAll(headphones)) {
                            publishHeadphoneRoute(headphones);
                            notifyPlaying();
                            return true;
                        }
                        break;
                    }
                }
                if (SystemClock.elapsedRealtime() >= deadline) break;
                SystemClock.sleep(10);
            }
            abortForHeadphones();
            return false;
        }

        private void onRoutingChanged(AudioRouting route) {
            synchronized (trackLock) {
                if (cancelled || track != route || !playing) return;
                Set<Integer> headphones = output.headphoneIds(output.routed(track), strict, true);
                if (headphones.containsAll(routedHeadphones)) {
                    publishHeadphoneRoute(headphones);
                    return;
                }
            }
            abortForHeadphones();
        }

        private void publishHeadphoneRoute(Set<Integer> headphones) {
            if (routedHeadphones.equals(headphones)) return;
            routedHeadphones = headphones;
            main.post(() -> {
                if (current == this && !cancelled) listener.onHeadphoneRoute(headphones);
            });
        }

        private void notifyPlaying() {
            playing = true;
            main.post(() -> {
                if (current == this && !cancelled) listener.onPlaying();
            });
        }

        private void abortForHeadphones() {
            cancel();
            main.post(() -> {
                if (current != this) return;
                current = null;
                listener.onHeadphonesLost();
            });
        }

        private void releaseTrack(boolean discard) {
            if (track == null) return;
            track.removeOnRoutingChangedListener(routeChanged);
            if (discard) {
                if (track.getPlayState() == AudioTrack.PLAYSTATE_PLAYING) track.pause();
                track.flush();
            }
            track.release();
            track = null;
        }

        private void drainPlayback() throws IOException {
            // Let the audio mixer continue past the last speech sample before releasing the track.
            play(new byte[TAIL_PADDING_FRAMES * PCM_FRAME_BYTES]);
            long deadline = SystemClock.elapsedRealtime() + DRAIN_TIMEOUT_MS;
            while (!cancelled) {
                synchronized (trackLock) {
                    if (cancelled || Integer.toUnsignedLong(track.getPlaybackHeadPosition())
                            >= framesWritten + primingFrames) return;
                }
                if (SystemClock.elapsedRealtime() >= deadline) throw new IOException("PCM output stalled");
                SystemClock.sleep(10);
            }
        }

        private void complete(boolean failed) {
            if (finished) return;
            finished = true;
            main.removeCallbacks(timeout);
            synchronized (trackLock) {
                releaseTrack(failed);
            }
            if (!cancelled) {
                Log.d(TAG, "Speech " + (failed ? "failed" : "finished")
                        + " after " + completedSegments + " segments");
            }
            main.post(() -> {
                if (current != this || cancelled) return;
                current = null;
                listener.onFinished(failed);
            });
        }
    }
}
