package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.LinkFacetFields;
import io.effective.retrieval.core.api.model.MigrationRiskFields;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import io.effective.retrieval.core.api.plugin.PacketExpansionDeclaration;
import io.effective.retrieval.core.api.plugin.PacketExpansionDeclaration.Direction;
import io.effective.retrieval.core.api.plugin.PacketExpansionDeclaration.Intent;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Feature 371 — the semantic tiers for java-source's own link types.
 *
 * <p>{@code calls} is {@link LinkTypeTier#STRUCTURAL_MEDIUM}, carried over unchanged from the
 * clustering SPI this contribution was promoted from.
 *
 * <p>{@code declares} is {@link LinkTypeTier#STRUCTURAL_MEDIUM}: a member sitting inside its
 * containing type is real structure within a single stack, the same strength as a call.
 *
 * <p>{@code has_risk} is {@link LinkTypeTier#WEAK}: an advisory migration-risk annotation that must
 * never outrank a structural edge.
 *
 * <p><b>OWNED by four plugins, DECLARED by two — the distinction matters.</b> java-source, properties,
 * spring-security and struts-xml all list {@code has_risk} in their descriptors, so any of them MAY
 * declare a tier for it. Exactly two do: this contribution and
 * {@code PropertiesLinkTypeContribution}, and both say {@code WEAK}. Identical tiers from two owners
 * are agreement, not a conflict; differing ones would raise {@code linktype.group.conflict} and
 * resolve to the lexicographically smaller plugin id — {@code java-source}, i.e. this file. Changing
 * the tier here without changing it there silently demotes the other declaration.
 */
public class JavaLinkTypeContribution implements LinkTypeSemanticContribution {
    @Override public String pluginId() { return "java-source"; }

    @Override public Map<String, LinkTypeTier> linkTypeTiers() {
        return Map.of(
                JavaCallEvidenceFactory.LINK_TYPE, LinkTypeTier.STRUCTURAL_MEDIUM,
                JavaDeclaresLinkExtractor.LINK_TYPE, LinkTypeTier.STRUCTURAL_MEDIUM,
                MigrationRiskFields.HAS_RISK, LinkTypeTier.WEAK);
    }

    @Override public boolean confirmsTypeUse(Link link) {
        if (!JavaTypeReferenceLinkExtractor.LINK_TYPE.equals(link.type())
                || !Boolean.FALSE.equals(link.fields().get(JavaTypeReferenceLinkExtractor.IMPORT_ONLY))
                || !(link.fields().get(LinkFacetFields.SITES) instanceof List<?> sites)
                || sites.isEmpty() || sites.size() > JavaTypeReferenceSites.KINDS.size()
                || link.evidence().size() != 1) return false;
        String reason = link.evidence().getFirst().reason();
        boolean witnessed = false;
        for (Object site : sites) {
            if (!(site instanceof String kind) || !JavaTypeReferenceSites.KINDS.contains(kind)
                    || JavaTypeReferenceSites.IMPORT_UNUSED.equals(kind)) return false;
            if (!JavaTypeReferenceSites.IMPORT_USED.equals(kind)
                    && reason.equals(JavaTypeReferenceLinkExtractor.REASON + ":" + kind)) witnessed = true;
        }
        return witnessed;
    }

    @Override public Set<String> ownedArtifactKinds() {
        return Set.of("java.class","java.interface","java.enum","java.record","java.annotation",
                "java.method","java.constructor","java.field","java.enum_constant",
                "java.record_component","java.annotation_member");
    }

    /**
     * Feature 501 (research R8): a {@code modify} packet for a type also carries its dependents — the types that
     * reference it, subclass it or implement it — followed from the seed only. Weights sit on the baseline scale:
     * a supertype edge as strong as {@code tests}, a type reference a little weaker.
     */
    @Override public List<PacketExpansionDeclaration> packetExpansions() {
        return List.of(
                new PacketExpansionDeclaration(JavaTypeReferenceLinkExtractor.LINK_TYPE, Intent.MODIFY,
                        Direction.INCOMING, 7000),
                new PacketExpansionDeclaration(JavaInheritanceLinkExtractor.EXTENDS, Intent.MODIFY,
                        Direction.INCOMING, 8000),
                new PacketExpansionDeclaration(JavaInheritanceLinkExtractor.IMPLEMENTS, Intent.MODIFY,
                        Direction.INCOMING, 8000));
    }
}
