package io.effective.retrieval.core.api.plugin;

import java.util.Map;

@FunctionalInterface
public interface PluginToolHandler {
    Object invoke(Map<String, Object> input);
}
