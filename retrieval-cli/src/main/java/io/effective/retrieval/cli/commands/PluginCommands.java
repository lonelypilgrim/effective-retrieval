package io.effective.retrieval.cli.commands;

public final class PluginCommands {
    private PluginCommands() {
    }

    public record ListPlugins() {
    }

    public record ListPluginTools(String pluginId) {
    }

    public record GetPluginDocs(String pluginId, String sectionId) {
        public boolean includeDetailedPlaybook() {
            return sectionId != null && !"overview".equals(sectionId) && !"playbooks".equals(sectionId);
        }
    }

    public record LifecycleStatus(String pluginId, boolean includeDiagnostics) {
    }
}
