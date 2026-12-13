package io.effective.retrieval.core.runtime.plugin;

import io.effective.retrieval.core.api.model.PluginDependency;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.PluginLifecycleRecord;
import io.effective.retrieval.core.api.model.PluginLifecycleState;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class PluginLifecycleService {
    public List<PluginLifecycleRecord> evaluate(List<PluginDescriptor> descriptors) {
        Set<String> enabled = new HashSet<>();
        descriptors.forEach(descriptor -> enabled.add(descriptor.id()));
        return descriptors.stream().map(descriptor -> record(descriptor, enabled)).toList();
    }

    private PluginLifecycleRecord record(PluginDescriptor descriptor, Set<String> enabled) {
        List<String> diagnostics = missingRequiredPlugins(descriptor, enabled);
        PluginLifecycleState state = diagnostics.isEmpty()
                ? PluginLifecycleState.DOCUMENTATION_REGISTERED
                : PluginLifecycleState.FAILED;
        return new PluginLifecycleRecord(descriptor.id(), descriptor.version(), "[0.1,1.0)",
                descriptor.artifactKinds(), descriptor.linkTypes(),
                descriptor.tools().stream().map(tool -> tool.name()).toList(),
                descriptor.documentation().stream()
                        .flatMap(doc -> doc.sections().stream())
                        .map(section -> section.id())
                        .toList(),
                "isolated-plugin-classloader-parent-first-core", state, diagnostics);
    }

    private List<String> missingRequiredPlugins(PluginDescriptor descriptor, Set<String> enabled) {
        return descriptor.required().stream()
                .filter(dependency -> !dependency.optional())
                .filter(dependency -> "PLUGIN".equals(dependency.type()))
                .filter(dependency -> !enabled.contains(dependency.id()))
                .map(PluginDependency::id)
                .map(id -> "plugin.required_missing:" + id)
                .toList();
    }
}
