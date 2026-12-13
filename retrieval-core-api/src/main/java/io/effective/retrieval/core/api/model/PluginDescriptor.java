package io.effective.retrieval.core.api.model;

import io.effective.retrieval.core.api.model.structural.StructuralAttribute;
import io.effective.retrieval.core.api.workflow.PluginPlaybook;
import io.effective.retrieval.core.api.workflow.SurfaceCapability;
import io.effective.retrieval.core.api.workflow.WorkflowDescriptor;
import java.util.List;

public record PluginDescriptor(
        String id,
        String version,
        List<PluginDependency> required,
        List<PluginDependency> optional,
        List<String> artifactKinds,
        List<String> linkTypes,
        List<String> diagnostics,
        List<PluginIntegrationRule> integrations,
        List<PluginToolDescriptor> tools,
        List<PluginDocumentation> documentation,
        List<SurfaceCapability> surfaces,
        List<WorkflowDescriptor> workflows,
        List<PluginPlaybook> playbooks,
        List<String> capabilities,
        // Feature 100: self-describing config schema — additive, back-compat overloads below.
        List<PluginConfigKey> configSchema,
        // Feature 178: optional per-edge-type metadata declarations (additive, back-compat overloads
        // below). Empty by default; the edgeTypeDeclarations() accessor derives bare-name declarations
        // from linkTypes() when this is empty (Option C, plugin-first).
        List<EdgeTypeDeclaration> edgeTypeDeclarations,
        // Feature 272: optional plugin-declared structural-attribute schema — LAST component (additive,
        // back-compat overloads below). Empty by default; a plugin returns the (kind, attribute,
        // cardinality, matchStyle, confidence) declarations that make its attributes structurally
        // searchable (the StructuralAttributeRegistry aggregates these across plugins).
        List<StructuralAttribute> structuralAttributes
) {
    /**
     * Feature 272: back-compat 16-arg overload (the pre-272 canonical call shape ending in
     * {@code edgeTypeDeclarations}): {@code structuralAttributes} defaults to {@link List#of()}.
     */
    public PluginDescriptor(
            String id,
            String version,
            List<PluginDependency> required,
            List<PluginDependency> optional,
            List<String> artifactKinds,
            List<String> linkTypes,
            List<String> diagnostics,
            List<PluginIntegrationRule> integrations,
            List<PluginToolDescriptor> tools,
            List<PluginDocumentation> documentation,
            List<SurfaceCapability> surfaces,
            List<WorkflowDescriptor> workflows,
            List<PluginPlaybook> playbooks,
            List<String> capabilities,
            List<PluginConfigKey> configSchema,
            List<EdgeTypeDeclaration> edgeTypeDeclarations
    ) {
        this(id, version, required, optional, artifactKinds, linkTypes, diagnostics, integrations, tools,
                documentation, surfaces, workflows, playbooks, capabilities, configSchema, edgeTypeDeclarations,
                List.of());
    }

    /**
     * Back-compat 15-arg overload (pre-178 call shape): {@code edgeTypeDeclarations} defaults to
     * {@link List#of()} (the accessor then derives from {@code linkTypes()}); {@code structuralAttributes}
     * defaults to {@link List#of()}.
     */
    public PluginDescriptor(
            String id,
            String version,
            List<PluginDependency> required,
            List<PluginDependency> optional,
            List<String> artifactKinds,
            List<String> linkTypes,
            List<String> diagnostics,
            List<PluginIntegrationRule> integrations,
            List<PluginToolDescriptor> tools,
            List<PluginDocumentation> documentation,
            List<SurfaceCapability> surfaces,
            List<WorkflowDescriptor> workflows,
            List<PluginPlaybook> playbooks,
            List<String> capabilities,
            List<PluginConfigKey> configSchema
    ) {
        this(id, version, required, optional, artifactKinds, linkTypes, diagnostics, integrations, tools,
                documentation, surfaces, workflows, playbooks, capabilities, configSchema, List.of(), List.of());
    }

    /**
     * Back-compat 14-arg overload (pre-100 call shape): {@code configSchema} and
     * {@code edgeTypeDeclarations} default to {@link List#of()}.
     */
    public PluginDescriptor(
            String id,
            String version,
            List<PluginDependency> required,
            List<PluginDependency> optional,
            List<String> artifactKinds,
            List<String> linkTypes,
            List<String> diagnostics,
            List<PluginIntegrationRule> integrations,
            List<PluginToolDescriptor> tools,
            List<PluginDocumentation> documentation,
            List<SurfaceCapability> surfaces,
            List<WorkflowDescriptor> workflows,
            List<PluginPlaybook> playbooks,
            List<String> capabilities
    ) {
        this(id, version, required, optional, artifactKinds, linkTypes, diagnostics, integrations, tools,
                documentation, surfaces, workflows, playbooks, capabilities, List.of(), List.of(), List.of());
    }

    /**
     * Back-compat 10-arg convenience overload: {@code surfaces}/{@code workflows}/{@code playbooks}/
     * {@code capabilities}/{@code configSchema} default to {@link List#of()}.
     */
    public PluginDescriptor(
            String id,
            String version,
            List<PluginDependency> required,
            List<PluginDependency> optional,
            List<String> artifactKinds,
            List<String> linkTypes,
            List<String> diagnostics,
            List<PluginIntegrationRule> integrations,
            List<PluginToolDescriptor> tools,
            List<PluginDocumentation> documentation
    ) {
        this(id, version, required, optional, artifactKinds, linkTypes, diagnostics, integrations, tools,
                documentation, List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
    }

    /**
     * Feature 178: the additive edge-type metadata SPI. Returns the stored declaration list when
     * non-empty; otherwise DERIVES one {@code EdgeTypeDeclaration {name, "", "varies", 1}} per name in
     * {@code linkTypes()}. This guarantees every plugin contributes declarations with zero mandatory
     * descriptor edits (Option C, plugin-first), while a plugin MAY supply richer metadata by passing a
     * non-empty 16th component.
     */
    public List<EdgeTypeDeclaration> edgeTypeDeclarations() {
        if (!edgeTypeDeclarations.isEmpty()) {
            return edgeTypeDeclarations;
        }
        return linkTypes.stream()
                .map(name -> new EdgeTypeDeclaration(name, "", "varies", 1))
                .toList();
    }

    public PluginDescriptor {
        required = List.copyOf(required == null ? List.of() : required);
        optional = List.copyOf(optional == null ? List.of() : optional);
        artifactKinds = List.copyOf(artifactKinds == null ? List.of() : artifactKinds);
        linkTypes = List.copyOf(linkTypes == null ? List.of() : linkTypes);
        diagnostics = List.copyOf(diagnostics == null ? List.of() : diagnostics);
        integrations = List.copyOf(integrations == null ? List.of() : integrations);
        tools = List.copyOf(tools == null ? List.of() : tools);
        documentation = List.copyOf(documentation == null ? List.of() : documentation);
        surfaces = List.copyOf(surfaces == null ? List.of() : surfaces);
        workflows = List.copyOf(workflows == null ? List.of() : workflows);
        playbooks = List.copyOf(playbooks == null ? List.of() : playbooks);
        capabilities = List.copyOf(capabilities == null ? List.of() : capabilities);
        configSchema = List.copyOf(configSchema == null ? List.of() : configSchema);
        edgeTypeDeclarations = List.copyOf(edgeTypeDeclarations == null ? List.of() : edgeTypeDeclarations);
        structuralAttributes = List.copyOf(structuralAttributes == null ? List.of() : structuralAttributes);
    }
}
