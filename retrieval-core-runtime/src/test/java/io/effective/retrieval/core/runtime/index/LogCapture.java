package io.effective.retrieval.core.runtime.index;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/**
 * Feature 252 (T001): thin test-only JUL log captor.
 *
 * <p>Given a {@link Logger}, saves its prior level, raises it to {@link Level#ALL},
 * attaches a {@link Handler} collecting full {@link LogRecord}s into a
 * {@link CopyOnWriteArrayList}, and on {@link #close()} removes the handler and
 * restores the prior level (so there is no cross-test JUL leakage). Mirrors the
 * captor pattern in {@code IncrementalTimingSubSpanTest}, but exposes full
 * {@code LogRecord}s so tests read {@link LogRecord#getLevel()} and
 * {@link LogRecord#getThrown()}.
 */
final class LogCapture implements AutoCloseable {

    private final Logger logger;
    private final Level priorLevel;
    private final Handler handler;
    private final CopyOnWriteArrayList<LogRecord> records = new CopyOnWriteArrayList<>();

    private LogCapture(Logger logger) {
        this.logger = logger;
        this.priorLevel = logger.getLevel();
        logger.setLevel(Level.ALL);
        this.handler = new Handler() {
            @Override public void publish(LogRecord record) { records.add(record); }
            @Override public void flush() { }
            @Override public void close() { }
        };
        handler.setLevel(Level.ALL);
        logger.addHandler(handler);
    }

    static LogCapture on(Class<?> loggingClass) {
        return new LogCapture(Logger.getLogger(loggingClass.getName()));
    }

    static LogCapture on(String loggerName) {
        return new LogCapture(Logger.getLogger(loggerName));
    }

    List<LogRecord> records() {
        return records;
    }

    @Override
    public void close() {
        logger.removeHandler(handler);
        logger.setLevel(priorLevel);
    }
}
