package io.effective.retrieval.tests;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.linkcensus.LinkTypeUtilizationReadModel;
import io.effective.retrieval.core.runtime.schema.LinkTypeGroupRegistry;
import io.effective.retrieval.core.runtime.schema.RankingScopeBaseline;
import io.effective.retrieval.core.runtime.service.search.GraphExpansionReranker;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 371 — the assertions that require the REAL plugin classpath, which only this module has.
 *
 * <p>{@code retrieval-core-runtime} cannot see plugin modules (plugins depend on core-api, never the
 * reverse), so a {@code ServiceLoader} scan inside its own tests legitimately finds nothing and an ON-path
 * assertion there would pass against an empty scope. That is a false green, and it is exactly why the
 * matrix test in that module uses an explicit fixture scope while the wiring is asserted here.
 *
 * <p>These are also the SC-001 / SC-003 / FR-004a population criteria: this feature is graded on whether
 * plugins actually DECLARE, not on whether the mechanism exists. The two prior additive extensions of the
 * edge-type seam — {@code reportWhenDropped} (268) and {@code negativeClaimPosture} (321) — both ship
 * with zero plugins populating them.
 */
class SemanticGroupRealClasspathTest {

    /**
     * The PRODUCTION overload — it builds the ownership oracle from the loaded plugins' own
     * descriptors. Using {@code OwnershipOracle.permissive()} here would test a configuration
     * production does not run, and would hide exactly the defect this feature had: the
     * unowned-declaration rule was implemented, tested and inert because every production call site
     * passed the permissive oracle.
     */
    private static LinkTypeGroupRegistry registry() {
        return LinkTypeGroupRegistry.fromServiceLoader(Thread.currentThread().getContextClassLoader());
    }

    /** Feature 526: the appendix follows production resolves from the same scan. */
    private static Set<String> follows() {
        return registry().acceptedAppendixFollows().keySet();
    }

    @Test
    @DisplayName("SC-001 clause 1: the declared population exceeds the pre-feature 13")
    void populationExceedsThePreFeatureThirteen() {
        // The anti-vacuity criterion. A build where the mechanism exists and coverage is still the
        // pre-feature eleven is a FAILED feature, not a partial one.
        assertThat(registry().declaredTypes())
                .as("feature 371 is graded on population, not on mechanism")
                .hasSizeGreaterThan(13);
    }

    @Test
    @DisplayName("SC-001 clause 2: EVERY link type either scope consumer follows carries a tier")
    void everyFrozenConsumerTypeCarriesATier() {
        // The count alone is not the criterion. SC-001's second sentence requires that every link type
        // named in either scope consumer's current set carries a declared tier — and a population
        // check of "> 13" passes happily while a frozen key has none. The diff gate caught that the
        // clause was unasserted.
        //
        // This is also the join that would break first if a plugin were renamed or dropped: the frozen
        // baseline would still name the type while no contribution declared it.
        RankingScopeBaseline baseline = RankingScopeBaseline.frozen();
        LinkTypeGroupRegistry registry = registry();

        Set<String> frozenTypes = new java.util.TreeSet<>();
        frozenTypes.addAll(baseline.appendixScope());
        frozenTypes.addAll(baseline.packetUnderstand().keySet());
        frozenTypes.addAll(baseline.packetModify().keySet());

        List<String> missing = frozenTypes.stream()
                .filter(t -> registry.tierOf(t).isEmpty())
                .toList();

        assertThat(missing)
                .as("every type a scope consumer follows must have a plugin saying what it MEANS; "
                        + "these are followed but undeclared")
                .isEmpty();
        assertThat(frozenTypes)
                .as("and the join must be over a non-empty set, or the emptiness above proves nothing")
                .hasSize(31);
    }

    @Test
    @DisplayName("SC-004 constancy control: the population metric can report its FAILING value")
    void populationMetricCanFail() {
        // A population metric that cannot report failure is a constant-true control, and feature 360
        // shipped three of those. Computed against an isolated empty registry — NOT the live loader,
        // which can never be empty.
        LinkTypeGroupRegistry empty =
                new LinkTypeGroupRegistry(java.util.List.of(), LinkTypeGroupRegistry.OwnershipOracle.permissive());

        assertThat(empty.declaredTypes())
                .as("the same measurement, on a zero-declaration fixture, must report the failing value")
                .isEmpty();
        assertThat(empty.declaredTypes().size()).isNotEqualTo(registry().declaredTypes().size());
    }

    @Test
    @DisplayName("SC-003 / FR-004a: the four orphan types carry a FOLLOWED tier, by name")
    void orphanTypesCarryFollowedTiers() {
        LinkTypeGroupRegistry registry = registry();

        // Asserted by name AND by tier. A plugin could satisfy "has a declaration" with CONFIG or WEAK
        // and still leave the motivating case unreachable, because the tier choice IS the reachability
        // decision — that is what FR-004a exists to prevent.
        for (String type : Set.of(
                "jaxrs.endpoint.handled_by",
                "jaxrs.endpoint.mounted_under",
                "entrypoint.profile.handled_by",
                "entrypoint.profile.service.handled_by")) {
            assertThat(registry.tierOf(type))
                    .as("%s must carry a declared tier", type)
                    .isPresent();
            assertThat(GraphExpansionReranker.FOLLOWED_TIERS)
                    .as("%s is declared %s, which is not a followed tier — SC-003 would fail silently",
                            type, registry.tierOf(type).orElseThrow())
                    .contains(registry.tierOf(type).orElseThrow());
        }
    }

    @Test
    @DisplayName("SC-003: the tier path admits a type outside the declared follows only when the control is ON")
    void theTierPathWidensOnlyUnderTheControlOnTheRealClasspath() {
        // Feature 527 retargeted this from jaxrs.endpoint.handled_by, which jaxrs now declares as an appendix follow:
        // follows() alone put it in scope, so the assertion no longer exercised the semanticGroupExpand control.
        // mounted_under is a followed tier, in no frozen table, and declared by no plugin.
        String probe = "jaxrs.endpoint.mounted_under";
        RetrievalControls off = RetrievalControls.defaults().withGraphExpand(true);
        RetrievalControls on = off.withSemanticGroupExpand(true);

        assertThat(follows()).doesNotContain(probe);
        assertThat(GraphExpansionReranker.FOLLOWED_TIERS).contains(registry().tierOf(probe).orElseThrow());
        assertThat(GraphExpansionReranker.effectiveScope(off, follows()))
                .as("outside the frozen eight and the declared follows, so the shipped default does not follow it")
                .doesNotContain(probe);
        assertThat(GraphExpansionReranker.effectiveScope(on, follows()))
                .as("its declared tier is followed, so the control admits it")
                .contains(probe);
    }

    @Test
    @DisplayName("the shipped default is the frozen eight plus the six declared handler links")
    void defaultIsTheFrozenEightPlusTheDeclaredHandlerLinks() {
        RetrievalControls off = RetrievalControls.defaults().withGraphExpand(true);

        // Feature 526: entrypoint-xml's three handler links. Feature 527: jaxrs, scheduling and web-xml declare one
        // each. The frozen baseline itself is untouched (the eight below are RankingScopeBaseline's, unedited).
        assertThat(follows()).containsExactlyInAnyOrder("entrypoint.profile.handled_by",
                "entrypoint.profile.service.handled_by", "entrypoint.profile.handler_bean",
                "jaxrs.endpoint.handled_by", "scheduling.runs", "web.routes_to");
        assertThat(GraphExpansionReranker.effectiveScope(off, follows()))
                .containsExactlyInAnyOrder(
                        "injects", "calls", "tests", "entrypoint.annotated.handled_by",
                        "web.handled_by", "spring.endpoint.handled_by",
                        "entrypoint.profile.service_route.invokes_service", "bean.backs_action",
                        "entrypoint.profile.handled_by", "entrypoint.profile.service.handled_by",
                        "entrypoint.profile.handler_bean",
                        "jaxrs.endpoint.handled_by", "scheduling.runs", "web.routes_to");
        assertThat(GraphExpansionReranker.effectiveScope(off, Set.of()))
                .containsExactlyInAnyOrderElementsOf(GraphExpansionReranker.SCOPED_LINK_TYPES);
    }

    @Test
    @DisplayName("the census names each 527 follow's plugin, read from the same accepted set")
    void theCensusAttributesEachNewFollowToItsPlugin() {
        // Feature 527 (T007): the census reads the registry's accepted set, so each type is followed by the appendix
        // under graphExpand alone and attributed to the plugin that declared it. The packet followers predate 527
        // (the frozen packet tables already name scheduling.runs and web.routes_to) and are unchanged.
        Set<String> types = Set.of("jaxrs.endpoint.handled_by", "scheduling.runs", "web.routes_to");
        Map<String, List<String>> followedBy = new TreeMap<>();
        new LinkTypeUtilizationReadModel(registry()).census(types, Map.of(), Set.of(), Map.of(),
                        false, "g1", RetrievalControls.defaults().withGraphExpand(true))
                .rows().forEach(row -> followedBy.put(row.linkType(), row.followedBy()));

        assertThat(followedBy).containsExactly(
                Map.entry("jaxrs.endpoint.handled_by", List.of("graph-appendix", "graph-appendix:jaxrs")),
                Map.entry("scheduling.runs",
                        List.of("graph-appendix", "graph-appendix:scheduling", "packet-understand")),
                Map.entry("web.routes_to",
                        List.of("graph-appendix", "graph-appendix:web-xml", "packet-understand", "packet-modify")));
    }

    @Test
    @DisplayName("WEAK and CONFIG declarations stay out of the appendix even when ON")
    void lowTierDeclarationsAreExcluded() {
        RetrievalControls on = RetrievalControls.defaults().withGraphExpand(true).withSemanticGroupExpand(true);
        LinkTypeGroupRegistry registry = registry();

        // Paired with a positive case: asserting only "these are absent" would pass if the widening
        // added nothing at all, which is the failure mode the seam's javadoc describes.
        // Feature 526: compared against graphExpand alone with the same follows, because the follows already
        // take the scope past the frozen eight whether or not the tier widening adds anything.
        RetrievalControls graphOnly = RetrievalControls.defaults().withGraphExpand(true);
        Set<String> withoutTiers = GraphExpansionReranker.effectiveScope(graphOnly, follows());
        assertThat(GraphExpansionReranker.effectiveScope(on, follows()))
                .as("the widening must actually widen, or the exclusions below prove nothing")
                .containsAll(withoutTiers)
                .hasSizeGreaterThan(withoutTiers.size());

        for (String weakOrConfig : Set.of("doc.contains", "doc.references", "javadoc.references",
                "documents", "security.protects")) {
            if (registry.tierOf(weakOrConfig).isEmpty()) {
                continue;
            }
            LinkTypeTier tier = registry.tierOf(weakOrConfig).orElseThrow();
            if (tier == LinkTypeTier.WEAK || tier == LinkTypeTier.CONFIG) {
                assertThat(GraphExpansionReranker.effectiveScope(on, follows()))
                        .as("%s is %s and must not flood a bounded subject-relevance walk",
                                weakOrConfig, tier)
                        .doesNotContain(weakOrConfig);
            }
        }
    }

    @Test
    @DisplayName("no conflict or unowned diagnostic fires on the shipped plugin set")
    void theShippedPluginSetMergesCleanly() {
        // Two things at once, under the PRODUCTION oracle. A conflict would mean two shipped plugins
        // disagree about an edge's meaning (has_risk has four owners, tests two). An unowned diagnostic
        // would mean a plugin declared a tier for a link type absent from its own descriptor — which
        // the permissive oracle used to accept silently.
        assertThat(registry().diagnostics())
                .as("every shipped declaration must be owned by its declaring plugin and agree with "
                        + "every co-owner")
                .isEmpty();
    }

    @Test
    @DisplayName("the production oracle keeps every shipped declaration — it does not silently drop any")
    void productionOracleDoesNotDropDeclarations() {
        // The counterpart to the cell above, and the reason it is not enough on its own: an oracle that
        // rejected EVERYTHING would also report no conflicts, with an empty registry. Pairing the two
        // is what makes the clean-merge assertion mean something.
        LinkTypeGroupRegistry production = registry();
        LinkTypeGroupRegistry permissive = LinkTypeGroupRegistry.fromServiceLoader(
                Thread.currentThread().getContextClassLoader(),
                LinkTypeGroupRegistry.OwnershipOracle.permissive());

        assertThat(production.declaredTypes())
                .as("wiring the real ownership oracle must not lose a single shipped declaration; if it "
                        + "does, a plugin is declaring a tier for a type missing from its own descriptor")
                .isEqualTo(permissive.declaredTypes());
    }
}
