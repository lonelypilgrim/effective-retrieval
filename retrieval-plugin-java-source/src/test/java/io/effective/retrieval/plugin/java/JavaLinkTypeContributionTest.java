package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.model.MigrationRiskFields;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import org.junit.jupiter.api.Test;
import java.util.ServiceLoader;

import static org.junit.jupiter.api.Assertions.*;

class JavaLinkTypeContributionTest {

    private LinkTypeSemanticContribution loadContribution() {
        return ServiceLoader.load(LinkTypeSemanticContribution.class).stream()
                .map(ServiceLoader.Provider::get)
                .filter(c -> c.pluginId().equals("java-source"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No LinkTypeSemanticContribution for java-source found via ServiceLoader"));
    }

    @Test
    void pluginId() {
        assertEquals("java-source", loadContribution().pluginId());
    }

    @Test
    void callsLinkTier() {
        assertEquals(LinkTypeTier.STRUCTURAL_MEDIUM, loadContribution().linkTypeTiers().get("calls"));
    }

    @Test
    void declaresLinkTier() {
        assertEquals(LinkTypeTier.STRUCTURAL_MEDIUM, loadContribution().linkTypeTiers().get("declares"));
    }

    /**
     * {@code has_risk} is co-owned with properties (and spring-security / struts-xml). The tiers must
     * MATCH across owners or the registry raises {@code linktype.group.conflict}; properties declares
     * WEAK, so this must too.
     */
    @Test
    void hasRiskLinkTierIsWeakMatchingProperties() {
        assertEquals(LinkTypeTier.WEAK,
                loadContribution().linkTypeTiers().get(MigrationRiskFields.HAS_RISK));
    }

    @Test
    void ownedArtifactKindsContainsJavaClass() {
        assertTrue(loadContribution().ownedArtifactKinds().contains("java.class"));
    }

    @Test
    void ownedArtifactKindsContainsJavaMethod() {
        assertTrue(loadContribution().ownedArtifactKinds().contains("java.method"));
    }

    /** Feature 490 (T024a): references_type gets no tier, so it ranks like any untiered link type. */
    @Test
    void referencesTypeHasNoLinkTier() {
        assertFalse(loadContribution().linkTypeTiers().containsKey("references_type"));
    }
}
