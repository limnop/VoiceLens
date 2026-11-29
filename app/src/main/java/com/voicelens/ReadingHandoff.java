package com.voicelens;

final class ReadingHandoff {
    interface TextProcessor {
        String process(String text) throws ProcessingException;
    }

    static final class ProcessingException extends Exception {
        ProcessingException(String message) {
            super(message);
        }
    }

    private final TextProcessor processor;

    ReadingHandoff(TextProcessor processor) {
        this.processor = processor;
    }

    String accept(String text) throws ProcessingException {
        String processed = processor.process(text);
        if (processed == null || processed.isEmpty()) {
            throw new ProcessingException("The processor produced no text");
        }
        return processed;
    }
}
