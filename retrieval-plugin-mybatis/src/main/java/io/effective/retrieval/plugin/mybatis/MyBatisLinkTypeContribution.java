package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import java.util.Map;
import java.util.Set;

/**
 * Feature 371 — the semantic tiers for the MyBatis plugin's own link types.
 *
 * <p>{@code reads}/{@code writes} are {@link LinkTypeTier#DATA_ACCESS}: a statement touching a table.
 *
 * <p>{@code class.implements_statement} is {@link LinkTypeTier#STRUCTURAL_MEDIUM} (feature 060 C4):
 * the structural bridge between the DAO {@code java.class} and its MyBatis statements — a
 * structurally meaningful coupling that stays within the persistence stack.
 */
public class MyBatisLinkTypeContribution implements LinkTypeSemanticContribution {
    @Override public String pluginId() { return "mybatis"; }

    @Override public Map<String, LinkTypeTier> linkTypeTiers() {
        return Map.of(
                "reads", LinkTypeTier.DATA_ACCESS,
                "writes", LinkTypeTier.DATA_ACCESS,
                ClassImplementsStatementLinkExtractor.LINK_TYPE, LinkTypeTier.STRUCTURAL_MEDIUM
        );
    }

    @Override public Set<String> ownedArtifactKinds() {
        return Set.of("mybatis.statement");
    }
}
