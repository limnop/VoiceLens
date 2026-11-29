package com.voicelens;

import java.util.Objects;

final class ReadingHandoff {
    interface Reader {
        boolean isReady();
        void read(String text);
    }

    private final Reader reader;

    ReadingHandoff(Reader reader) {
        this.reader = reader;
    }

    Runnable accept(String text) {
        Objects.requireNonNull(text);
        return reader.isReady() ? () -> reader.read(text) : null;
    }
}
