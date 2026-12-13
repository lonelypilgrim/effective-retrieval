package io.effective.retrieval.core.runtime.plugin;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.NamespacedName;
import io.effective.retrieval.core.api.model.PluginDependency;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.runtime.schema.SchemaRegistry;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class ServiceLoaderPluginCatalog {
    private final SchemaRegistry registry;

    public ServiceLoaderPluginCatalog(SchemaRegistry registry) {
        this.registry = registry;
    }

    public List<Diagnostic> validate(List<PluginDescriptor> descriptors) {
        Set<String> enabled = new HashSet<>();
        for (PluginDescriptor descriptor : descriptors) {
            enabled.add(descriptor.id());
        }
        List<Diagnostic> diagnostics = new ArrayList<>();
        for (PluginDescriptor descriptor : descriptors) {
            boolean validShape = validateDescriptorShape(descriptor, diagnostics);
            for (PluginDependency dependency : descriptor.required()) {
                if (!dependency.optional() && "PLUGIN".equals(dependency.type()) && !enabled.contains(dependency.id())) {
                    diagnostics.add(diagnostic("plugin.required_missing", DiagnosticSeverity.ERROR, descriptor.id()));
                }
            }
            for (PluginDependency dependency : descriptor.optional()) {
                if ("CAPABILITY".equals(dependency.type())) {
                    diagnostics.add(diagnostic("plugin.optional_missing", DiagnosticSeverity.WARN, descriptor.id()));
                }
            }
            if (validShape) {
                descriptor.artifactKinds().forEach(registry::registerArtifactKind);
                descriptor.linkTypes().forEach(registry::registerLinkType);
            }
        }
        return diagnostics;
    }

    public List<PluginSummary> summaries(List<PluginDescriptor> descriptors) {
        return descriptors.stream()
                .map(descriptor -> new PluginSummary(descriptor.id(), descriptor.version(), "ENABLED", List.of()))
                .toList();
    }

    private boolean validateDescriptorShape(PluginDescriptor descriptor, List<Diagnostic> diagnostics) {
        try {
            NamespacedName.requireValid(descriptor.id(), "plugin id");
            descriptor.artifactKinds().forEach(kind -> NamespacedName.requireValid(kind, "artifact kind"));
            descriptor.linkTypes().forEach(type -> NamespacedName.requireValid(type, "link type"));
            descriptor.diagnostics().forEach(code -> NamespacedName.requireValid(code, "diagnostic code"));
            return true;
        } catch (IllegalArgumentException ex) {
            diagnostics.add(diagnostic("plugin.invalid_descriptor", DiagnosticSeverity.ERROR, descriptor.id()));
            return false;
        }
    }

    private Diagnostic diagnostic(String code, DiagnosticSeverity severity, String pluginId) {
        return new Diagnostic(code, severity, code + " for " + pluginId, List.of(), null, List.of(),
                "Fix plugin descriptor", "catalog", "core");
    }
}
