package io.effective.retrieval.core.api.model;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

public record ProjectProfile(
        String id,
        Path projectRoot,
        List<String> includePatterns,
        List<String> excludePatterns,
        Map<String, Object> pluginSettings,
        List<ManualLinkSpec> manualLinks,
        Map<String, List<String>> sourceRoots,
        String profileHash
) {
    public ProjectProfile {
        includePatterns = List.copyOf(includePatterns == null ? List.of() : includePatterns);
        excludePatterns = List.copyOf(excludePatterns == null ? List.of() : excludePatterns);
        pluginSettings = Map.copyOf(pluginSettings == null ? Map.of() : pluginSettings);
        manualLinks = List.copyOf(manualLinks == null ? List.of() : manualLinks);
        sourceRoots = Map.copyOf(sourceRoots == null ? Map.of() : sourceRoots);
    }
}
