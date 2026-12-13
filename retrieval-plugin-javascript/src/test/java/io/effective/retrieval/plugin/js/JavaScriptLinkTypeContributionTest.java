package io.effective.retrieval.plugin.js;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import org.junit.jupiter.api.Test;
import java.util.ServiceLoader;

import static org.junit.jupiter.api.Assertions.*;

class JavaScriptLinkTypeContributionTest {

    private LinkTypeSemanticContribution loadContribution() {
        return ServiceLoader.load(LinkTypeSemanticContribution.class).stream()
                .map(ServiceLoader.Provider::get)
                .filter(c -> c.pluginId().equals("javascript"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No LinkTypeSemanticContribution for javascript found via ServiceLoader"));
    }

    @Test
    void pluginId() {
        assertEquals("javascript", loadContribution().pluginId());
    }

    @Test
    void linkTypeTiersCoverNewLinkTypes() {
        var tiers = loadContribution().linkTypeTiers();
        assertEquals(LinkTypeTier.CROSS_STACK, tiers.get("js.calls_endpoint"));
        assertEquals(LinkTypeTier.STRUCTURAL_MEDIUM, tiers.get("js.imports"));
        assertEquals(2, tiers.size());
    }

    @Test
    void ownedArtifactKindsContainsJsFile() {
        assertTrue(loadContribution().ownedArtifactKinds().contains("js.file"));
    }
}
