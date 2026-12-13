package io.effective.retrieval.tests.incremental;

import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 173 (FR-A6 / T005): an incremental run emits SEPARATE {@code luceneCommit=},
 * {@code snapshotBuildSave=}, and {@code factCacheLoad=} timing sub-spans (the SC-001 / SC-002
 * measurement basis), splitting the pre-feature combined {@code luceneCommitPlusSnapshot=} span. The
 * split is present ONLY on the (forced) incremental path.
 */
class IncrementalTimingSubSpanTest {

    private List<RetrievalPlugin> nodePlugins() {
        return List.of(new NodeFixturePlugin());
    }

    private static void write(Path root, String rel, String content) throws IOException {
        MultiPluginFixture.write(root, rel, content);
    }

    @Test
    void incrementalRunEmitsSplitTimingSubSpans(@TempDir Path a) throws IOException {
        Path proj = a.resolve("proj");
        Files.createDirectories(proj);
        write(proj, "a.node", "A1|Alpha1|B1\n");
        write(proj, "b.node", "B1|Bravo1|C1\n");
        write(proj, "c.node", "C1|Charlie1|\n");
        IncrementalOracleHarness.index(proj, nodePlugins());

        Logger timingLog = Logger.getLogger(IndexingCoordinator.class.getName() + ".incrementalTiming");
        Level prior = timingLog.getLevel();
        timingLog.setLevel(Level.ALL);
        CopyOnWriteArrayList<String> messages = new CopyOnWriteArrayList<>();
        Handler handler = new Handler() {
            @Override public void publish(LogRecord record) { messages.add(record.getMessage()); }
            @Override public void flush() { }
            @Override public void close() { }
        };
        handler.setLevel(Level.ALL);
        timingLog.addHandler(handler);
        try {
            write(proj, "b.node", "B1|Bravo1RENAMED|C1\n");
            IncrementalOracleHarness.index(proj, nodePlugins());
        } finally {
            timingLog.removeHandler(handler);
            timingLog.setLevel(prior);
        }

        String split = messages.stream().filter(m -> m.contains("incremental component split"))
                .reduce((x, y) -> y).orElseThrow();
        assertThat(split).contains("luceneCommit=").contains("snapshotBuildSave=").contains("factCacheLoad=");
        // FR-A6: the combined pre-feature span is split out, not emitted.
        assertThat(split).doesNotContain("luceneCommitPlusSnapshot=");
    }
}
