package io.effective.retrieval.core.api.model;

import java.util.List;

public record PluginDocumentation(String pluginId, List<PluginDocumentationSection> sections) {
    public PluginDocumentation {
        sections = List.copyOf(sections == null ? List.of() : sections);
    }
}
