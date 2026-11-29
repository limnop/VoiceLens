package com.voicelens;

import android.content.Context;
import android.media.AudioAttributes;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;

import java.text.BreakIterator;
import java.util.Locale;
import java.util.UUID;

final class SystemSpeech implements ReadingHandoff.Reader, AutoCloseable {
    private final TextToSpeech engine;
    private volatile String activeRequest;
    private boolean ready;

    SystemSpeech(Context context, Runnable onError) {
        Handler main = new Handler(Looper.getMainLooper());
        engine = new TextToSpeech(context, status -> main.post(() -> onInitialized(status)));
        engine.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override public void onStart(String id) {}
            @Override public void onDone(String id) {}
            @Override public void onError(String id) {
                main.post(() -> {
                    if (activeRequest != null && id != null && id.startsWith(activeRequest)) {
                        activeRequest = null;
                        engine.stop();
                        onError.run();
                    }
                });
            }
        });
    }

    private void onInitialized(int status) {
        ready = status == TextToSpeech.SUCCESS;
        if (ready) {
            engine.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build());
        }
    }

    @Override public boolean isReady() {
        return ready;
    }

    @Override public void read(String text) {
        int limit = TextToSpeech.getMaxSpeechInputLength();
        BreakIterator boundaries = BreakIterator.getLineInstance(Locale.getDefault());
        boundaries.setText(text);
        activeRequest = UUID.randomUUID().toString();
        int start = 0;
        int part = 0;
        while (start < text.length()) {
            int end = Math.min(start + limit, text.length());
            if (end < text.length()) {
                int boundary = boundaries.preceding(end + 1);
                if (boundary > start) {
                    end = boundary;
                } else if (Character.isHighSurrogate(text.charAt(end - 1))) {
                    end--;
                }
            }
            int result = engine.speak(text.substring(start, end),
                    part == 0 ? TextToSpeech.QUEUE_FLUSH : TextToSpeech.QUEUE_ADD,
                    null, activeRequest + "-" + part);
            if (result == TextToSpeech.ERROR) {
                // Some engines report a synchronous failure without a progress callback.
                activeRequest = null;
                engine.stop();
                throw new IllegalStateException("Speech request rejected");
            }
            start = end;
            part++;
        }
    }

    @Override public void close() {
        activeRequest = null;
        engine.stop();
        engine.shutdown();
    }
}
