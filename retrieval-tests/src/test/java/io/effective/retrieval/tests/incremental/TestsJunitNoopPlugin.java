package io.effective.retrieval.tests.incremental;

import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.util.List;

/**
 * Feature 157 fixture: a second PER-FILE-SAFE plugin (id {@code tests-junit}) that emits nothing.
 * Used by the fallback matrix to change the ACTIVE plugin set between runs (plugin_set_changed) while
 * keeping every active plugin per-file-safe.
 */
public final class TestsJunitNoopPlugin implements RetrievalPlugin {
    @Override
    public PluginDescriptor descriptor() {
        return new PluginDescriptor("tests-junit", "0.1.0", List.of(), List.of(),
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(),
                List.of(io.effective.retrieval.core.api.plugin.IncrementalCapabilities.PER_FILE_SAFE),
                List.of());
    }
}
