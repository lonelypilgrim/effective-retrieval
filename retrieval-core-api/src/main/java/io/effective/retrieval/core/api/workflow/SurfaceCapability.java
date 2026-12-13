package io.effective.retrieval.core.api.workflow;

import io.effective.retrieval.core.api.model.NamespacedName;
import java.util.List;

public record SurfaceCapability(
        String id,
        String pluginId,
        List<String> artifactKinds,
        List<String> linkTypes,
        List<String> fileFamilies,
        List<String> workflowRoles,
        boolean supportsEvidence,
        List<String> supportedControls
) {
    public SurfaceCapability {
        id = NamespacedName.requireValid(id, "surface capability id");
        pluginId = pluginId == null ? "" : pluginId.trim();
        artifactKinds = List.copyOf(artifactKinds == null ? List.of() : artifactKinds);
        linkTypes = List.copyOf(linkTypes == null ? List.of() : linkTypes);
        fileFamilies = List.copyOf(fileFamilies == null ? List.of() : fileFamilies);
        workflowRoles = List.copyOf(workflowRoles == null ? List.of() : workflowRoles);
        supportedControls = List.copyOf(supportedControls == null ? List.of() : supportedControls);
    }
}

