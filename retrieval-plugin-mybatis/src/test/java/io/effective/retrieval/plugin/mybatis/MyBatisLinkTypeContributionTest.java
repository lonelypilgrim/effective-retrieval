package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import org.junit.jupiter.api.Test;
import java.util.ServiceLoader;

import static org.junit.jupiter.api.Assertions.*;

class MyBatisLinkTypeContributionTest {

    private LinkTypeSemanticContribution loadContribution() {
        return ServiceLoader.load(LinkTypeSemanticContribution.class).stream()
                .map(ServiceLoader.Provider::get)
                .filter(c -> c.pluginId().equals("mybatis"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No LinkTypeSemanticContribution for mybatis found via ServiceLoader"));
    }

    @Test
    void pluginId() {
        assertEquals("mybatis", loadContribution().pluginId());
    }

    @Test
    void readsLinkTier() {
        assertEquals(LinkTypeTier.DATA_ACCESS, loadContribution().linkTypeTiers().get("reads"));
    }

    @Test
    void writesLinkTier() {
        assertEquals(LinkTypeTier.DATA_ACCESS, loadContribution().linkTypeTiers().get("writes"));
    }

    @Test
    void classImplementsStatementLinkTier() {
        assertEquals(LinkTypeTier.STRUCTURAL_MEDIUM,
                loadContribution().linkTypeTiers().get("class.implements_statement"));
    }

    @Test
    void ownedArtifactKindsContainsMyBatisStatement() {
        assertTrue(loadContribution().ownedArtifactKinds().contains("mybatis.statement"));
    }
}
