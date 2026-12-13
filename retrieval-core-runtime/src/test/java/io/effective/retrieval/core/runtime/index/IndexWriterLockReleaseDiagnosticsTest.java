package io.effective.retrieval.core.runtime.index;

import java.io.IOException;
import java.nio.channels.ClosedChannelException;
import java.nio.file.Path;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 252 (T012): site 4 — {@link IndexWriterLock.LockHandle#close()} release failure now logs a
 * single WARNING with the throwable (FR-001a) while still returning normally (swallow preserved,
 * FR-004).
 *
 * <p>Pinned deterministic trigger: pre-close the handle's underlying {@code FileChannel} via the
 * package-private {@code channel()} accessor (T017) so {@code lock.release()} raises a real
 * {@link ClosedChannelException} (an {@code IOException}). The subsequent {@code channel.close()} on the
 * already-closed channel is a contract no-op and does NOT throw — so exactly ONE WARNING record is
 * expected (site 4 only; site 5 is covered-by-pattern, REVISE#4).
 */
class IndexWriterLockReleaseDiagnosticsTest {

    @TempDir
    Path project;

    @Test
    void releaseFailureLogsSingleWarningAndCloseReturnsNormally() throws IOException {
        IndexWriterLock.LockHandle handle = new IndexWriterLock().tryAcquire(project).orElseThrow();

        // Pre-close the underlying channel so lock.release() throws ClosedChannelException.
        handle.channel().close();

        try (LogCapture capture = LogCapture.on(IndexWriterLock.class)) {
            // Must NOT rethrow — swallow preserved (FR-004).
            handle.close();

            List<LogRecord> warnings = capture.records().stream()
                    .filter(r -> r.getLevel() == Level.WARNING)
                    .toList();
            assertThat(warnings).hasSize(1);
            LogRecord rec = warnings.get(0);
            assertThat(rec.getThrown()).isInstanceOf(IOException.class);
            assertThat(rec.getThrown()).isInstanceOf(ClosedChannelException.class);
            assertThat(rec.getMessage())
                    .contains("index writer lock release")
                    .contains("index-writer.lock");
        }
    }
}
