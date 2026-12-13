package io.effective.retrieval.plugin.annotationentrypoint;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import org.junit.jupiter.api.Test;
import java.util.ServiceLoader;

import static org.junit.jupiter.api.Assertions.*;

class AnnotationEntrypointLinkTypeContributionTest {

    private LinkTypeSemanticContribution loadContribution() {
        return ServiceLoader.load(LinkTypeSemanticContribution.class).stream()
                .map(ServiceLoader.Provider::get)
                .filter(c -> c.pluginId().equals("annotation-entrypoint"))
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "No LinkTypeSemanticContribution for annotation-entrypoint found via ServiceLoader"));
    }

    @Test
    void pluginId() {
        assertEquals("annotation-entrypoint", loadContribution().pluginId());
    }

    @Test
    void annotatedHandledByLinkTier() {
        assertEquals(LinkTypeTier.CROSS_STACK,
                loadContribution().linkTypeTiers().get("entrypoint.annotated.handled_by"));
    }

    @Test
    void declaresExactlyOneLinkType() {
        assertEquals(1, loadContribution().linkTypeTiers().size());
    }

    @Test
    void undeclaredNeighbourLinkTypeHasNoTier() {
        assertNull(loadContribution().linkTypeTiers().get("handled_by"));
    }

    @Test
    void ownedArtifactKinds() {
        assertTrue(loadContribution().ownedArtifactKinds().contains("entrypoint.annotated"));
        assertEquals(1, loadContribution().ownedArtifactKinds().size());
    }
}
