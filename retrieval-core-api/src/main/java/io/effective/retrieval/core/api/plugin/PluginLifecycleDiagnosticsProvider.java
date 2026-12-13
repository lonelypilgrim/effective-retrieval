package io.effective.retrieval.core.api.plugin;

import io.effective.retrieval.core.api.model.PluginLifecycleRecord;
import java.util.List;

public interface PluginLifecycleDiagnosticsProvider {
    List<PluginLifecycleRecord> lifecycleRecords();
}
