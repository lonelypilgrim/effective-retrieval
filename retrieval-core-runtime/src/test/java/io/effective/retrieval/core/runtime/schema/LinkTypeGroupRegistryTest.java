package io.effective.retrieval.core.runtime.schema;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 371 — merge semantics of the single shared link-type projection.
 *
 * <p>Carries forward the coverage of the deleted {@code ClusteringLinkContributionRegistryTest} and
 * {@code ClusteringLinkContributionRegistryEdgeTest}, with two behaviours deliberately <b>changed</b>
 * rather than ported, each asserted here in its new form:
 *
 * <ul>
 *   <li>duplicate resolution was <b>first-arrival</b> and is now <b>plugin-id order</b>, because
 *       first-arrival varies with classpath ordering (plan D2);</li>
 *   <li>the duplicate diagnostic was {@code clustering.unknown_link_kind} — a misnomer, since the kind
 *       was known and duplicated — and is now {@code linktype.group.conflict}, raised only when the
 *       two tiers actually <b>differ</b>.</li>
 * </ul>
 */
class LinkTypeGroupRegistryTest {

    private static LinkTypeSemanticContribution contribution(String pluginId,
                                                             Map<String, LinkTypeTier> tiers,
                                                             Set<String> kinds) {
        return new LinkTypeSemanticContribution() {
            @Override
            public String pluginId() {
                return pluginId;
            }

            @Override
            public Map<String, LinkTypeTier> linkTypeTiers() {
                return tiers;
            }

            @Override
            public Set<String> ownedArtifactKinds() {
                return kinds;
            }
        };
    }

    /** An oracle in which every plugin owns everything it declares. */
    private static LinkTypeGroupRegistry.OwnershipOracle ownsEverything() {
        return LinkTypeGroupRegistry.OwnershipOracle.permissive();
    }

    @Nested
    @DisplayName("disjoint declarations")
    class Disjoint {

        @Test
        @DisplayName("each plugin's tiers are resolved, an undeclared type is empty, and nothing is reported")
        void disjointLinkTypesAreResolvedCorrectly() {
            LinkTypeGroupRegistry registry = new LinkTypeGroupRegistry(List.of(
                    contribution("plugin-a",
                            Map.of("java.calls", LinkTypeTier.STRUCTURAL_STRONG,
                                    "spring.inject", LinkTypeTier.CROSS_STACK),
                            Set.of("java.class")),
                    contribution("plugin-b",
                            Map.of("mybatis.query", LinkTypeTier.DATA_ACCESS),
                            Set.of("mybatis.statement"))),
                    ownsEverything());

            assertThat(registry.tierOf("java.calls")).contains(LinkTypeTier.STRUCTURAL_STRONG);
            assertThat(registry.tierOf("spring.inject")).contains(LinkTypeTier.CROSS_STACK);
            assertThat(registry.tierOf("mybatis.query")).contains(LinkTypeTier.DATA_ACCESS);
            assertThat(registry.tierOf("unknown.kind")).isEmpty();
            assertThat(registry.diagnostics()).isEmpty();
        }

        @Test
        @DisplayName("declaringPlugin names the plugin whose declaration is in force")
        void declaringPluginReturnsTheOwner() {
            LinkTypeGroupRegistry registry = new LinkTypeGroupRegistry(List.of(
                    contribution("plugin-a", Map.of("type.a", LinkTypeTier.WEAK), Set.of()),
                    contribution("plugin-b", Map.of("type.b", LinkTypeTier.WEAK), Set.of())),
                    ownsEverything());

            assertThat(registry.declaringPlugin("type.a")).contains("plugin-a");
            assertThat(registry.declaringPlugin("type.b")).contains("plugin-b");
            assertThat(registry.declaringPlugin("unknown")).isEmpty();
        }

        @Test
        @DisplayName("artifactKindToPlugin maps every owned kind and nothing else")
        void artifactKindToPluginBuiltCorrectly() {
            LinkTypeGroupRegistry registry = new LinkTypeGroupRegistry(List.of(
                    contribution("plugin-a", Map.of(), Set.of("java.class", "java.method")),
                    contribution("plugin-b", Map.of(), Set.of("spring.bean"))),
                    ownsEverything());

            assertThat(registry.artifactKindToPlugin())
                    .containsEntry("java.class", "plugin-a")
                    .containsEntry("java.method", "plugin-a")
                    .containsEntry("spring.bean", "plugin-b")
                    .doesNotContainKey("unregistered.kind");
            assertThat(registry.ownedArtifactKinds())
                    .containsExactlyInAnyOrder("java.class", "java.method", "spring.bean");
        }
    }

    @Nested
    @DisplayName("conflict resolution")
    class Conflicts {

        @Test
        @DisplayName("a differing tier resolves by plugin-id order, not arrival order, and is reported")
        void differingTierResolvesByPluginIdOrder() {
            // 'zulu' arrives FIRST and 'alpha' second. Under the old first-arrival rule zulu would
            // win; under plugin-id order alpha does. Feeding them in this order is the whole point.
            LinkTypeGroupRegistry registry = new LinkTypeGroupRegistry(List.of(
                    contribution("zulu", Map.of("shared.link", LinkTypeTier.WEAK), Set.of()),
                    contribution("alpha", Map.of("shared.link", LinkTypeTier.STRUCTURAL_STRONG), Set.of())),
                    ownsEverything());

            assertThat(registry.tierOf("shared.link")).contains(LinkTypeTier.STRUCTURAL_STRONG);
            assertThat(registry.declaringPlugin("shared.link")).contains("alpha");
            assertThat(registry.diagnostics()).hasSize(1);
            assertThat(registry.diagnostics().getFirst())
                    .startsWith(LinkTypeGroupRegistry.CODE_CONFLICT)
                    .contains("shared.link")
                    .contains("'alpha' wins by plugin-id order");
        }

        @Test
        @DisplayName("reversing the input order changes nothing — the rule is a property of the declarations")
        void resolutionIsIndependentOfArrivalOrder() {
            LinkTypeSemanticContribution zulu =
                    contribution("zulu", Map.of("shared.link", LinkTypeTier.WEAK), Set.of());
            LinkTypeSemanticContribution alpha =
                    contribution("alpha", Map.of("shared.link", LinkTypeTier.STRUCTURAL_STRONG), Set.of());

            LinkTypeGroupRegistry forward = new LinkTypeGroupRegistry(List.of(zulu, alpha), ownsEverything());
            LinkTypeGroupRegistry reversed = new LinkTypeGroupRegistry(List.of(alpha, zulu), ownsEverything());

            assertThat(forward.tierOf("shared.link")).isEqualTo(reversed.tierOf("shared.link"));
            assertThat(forward.declaringPlugin("shared.link")).isEqualTo(reversed.declaringPlugin("shared.link"));
        }

        @Test
        @DisplayName("an IDENTICAL tier from a second owner is agreement, not a conflict")
        void identicalTiersFromTwoOwnersAreNotAConflict() {
            // has_risk has four real owners and tests two. Reporting agreement as a conflict would
            // make the diagnostic worthless on exactly the types where it matters most.
            LinkTypeGroupRegistry registry = new LinkTypeGroupRegistry(List.of(
                    contribution("java-source", Map.of("has_risk", LinkTypeTier.WEAK), Set.of()),
                    contribution("properties", Map.of("has_risk", LinkTypeTier.WEAK), Set.of()),
                    contribution("struts-xml", Map.of("has_risk", LinkTypeTier.WEAK), Set.of())),
                    ownsEverything());

            assertThat(registry.tierOf("has_risk")).contains(LinkTypeTier.WEAK);
            assertThat(registry.diagnostics()).isEmpty();
        }

        @Test
        @DisplayName("a duplicate plugin id is reported, because it is the tie-break key")
        void duplicatePluginIdIsReported() {
            LinkTypeGroupRegistry registry = new LinkTypeGroupRegistry(List.of(
                    contribution("same-id", Map.of("a", LinkTypeTier.WEAK), Set.of()),
                    contribution("same-id", Map.of("b", LinkTypeTier.WEAK), Set.of())),
                    ownsEverything());

            assertThat(registry.diagnostics())
                    .anySatisfy(d -> assertThat(d)
                            .startsWith(LinkTypeGroupRegistry.CODE_DUPLICATE_PLUGIN_ID)
                            .contains("same-id"));
            // Both declarations still land: a duplicate id is an ambiguity to report, not a reason to
            // discard a plugin's vocabulary.
            assertThat(registry.tierOf("a")).contains(LinkTypeTier.WEAK);
            assertThat(registry.tierOf("b")).contains(LinkTypeTier.WEAK);
        }
    }

    @Nested
    @DisplayName("ownership")
    class Ownership {

        @Test
        @DisplayName("a declaration for a type the plugin does not own is IGNORED with its own code")
        void unownedDeclarationIsIgnoredNotMerged() {
            Map<String, Set<String>> owned = new LinkedHashMap<>();
            owned.put("plugin-a", Set.of("owned.type"));

            LinkTypeGroupRegistry registry = new LinkTypeGroupRegistry(List.of(
                    contribution("plugin-a",
                            Map.of("owned.type", LinkTypeTier.DATA_ACCESS,
                                    "someone.elses.type", LinkTypeTier.STRUCTURAL_STRONG),
                            Set.of())),
                    LinkTypeGroupRegistry.OwnershipOracle.of(owned));

            assertThat(registry.tierOf("owned.type")).contains(LinkTypeTier.DATA_ACCESS);
            assertThat(registry.tierOf("someone.elses.type"))
                    .as("an unowned declaration must not become a real membership")
                    .isEmpty();
            assertThat(registry.diagnostics()).hasSize(1);
            assertThat(registry.diagnostics().getFirst())
                    .startsWith(LinkTypeGroupRegistry.CODE_UNOWNED)
                    .contains("plugin-a")
                    .contains("someone.elses.type");
        }

        @Test
        @DisplayName("the unowned code is distinct from the conflict code")
        void unownedAndConflictAreDifferentCodes() {
            // Paired deliberately: a single test for either alone would pass if both emitted the same
            // string, and an operator could not tell a stray declaration from a real disagreement.
            assertThat(LinkTypeGroupRegistry.CODE_UNOWNED)
                    .isNotEqualTo(LinkTypeGroupRegistry.CODE_CONFLICT)
                    .isNotEqualTo(LinkTypeGroupRegistry.CODE_DUPLICATE_PLUGIN_ID);
        }
    }

    @Nested
    @DisplayName("empty and edge states")
    class EdgeStates {

        @Test
        @DisplayName("an empty registry answers empty for every query and reports nothing")
        void emptyRegistryReturnsEmptyForAllQueries() {
            LinkTypeGroupRegistry registry = new LinkTypeGroupRegistry(List.of(), ownsEverything());

            assertThat(registry.tierOf("anything")).isEmpty();
            assertThat(registry.declaredTypes()).isEmpty();
            assertThat(registry.ownedArtifactKinds()).isEmpty();
            assertThat(registry.artifactKindToPlugin()).isEmpty();
            assertThat(registry.diagnostics()).isEmpty();
        }

        @Test
        @DisplayName("every tier is present in the projection even with no members (FR-019)")
        void tiersWithNoMembersAreListedNotOmitted() {
            LinkTypeGroupRegistry registry = new LinkTypeGroupRegistry(List.of(
                    contribution("plugin-a", Map.of("only.one", LinkTypeTier.CONFIG), Set.of())),
                    ownsEverything());

            for (LinkTypeTier tier : LinkTypeTier.values()) {
                assertThat(registry.typesInTier(tier))
                        .as("tier %s must be present even when empty — an omitted tier is "
                                + "indistinguishable from an unknown one", tier)
                        .isNotNull();
            }
            assertThat(registry.typesInTier(LinkTypeTier.CONFIG)).containsExactly("only.one");
            assertThat(registry.typesInTier(LinkTypeTier.WEAK)).isEmpty();
        }

        @Test
        @DisplayName("declaredTypes is sorted, so any report built on it is deterministic")
        void declaredTypesIsSorted() {
            LinkTypeGroupRegistry registry = new LinkTypeGroupRegistry(List.of(
                    contribution("p", new LinkedHashMap<>(Map.of(
                            "zeta", LinkTypeTier.WEAK,
                            "alpha", LinkTypeTier.WEAK,
                            "mid", LinkTypeTier.WEAK)), Set.of())),
                    ownsEverything());

            assertThat(registry.declaredTypes()).containsExactly("alpha", "mid", "zeta");
        }
    }
}
