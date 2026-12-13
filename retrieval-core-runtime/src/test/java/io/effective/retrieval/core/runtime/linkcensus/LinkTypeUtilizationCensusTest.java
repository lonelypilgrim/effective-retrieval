package io.effective.retrieval.core.runtime.linkcensus;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import io.effective.retrieval.core.runtime.schema.LinkTypeGroupRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 371 — census honesty (TQ-008c) and the sabotage leg (TQ-006 / SC-009).
 *
 * <p>Every cell here asserts that a DISTINCT state is DISTINGUISHABLE. The failure mode this instrument
 * has to avoid is collapsing "not measured", "measured at zero", "excluded by rule", "producer switched
 * off" and "nobody declares it" into a single blank cell — each is a different fact about a different
 * cause, and a census that prints the same thing for all five is worse than no census, because it looks
 * like an answer.
 */
class LinkTypeUtilizationCensusTest {

    private static LinkTypeSemanticContribution contribution(String pluginId, Map<String, LinkTypeTier> tiers) {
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
                return Set.of();
            }
        };
    }

    private static LinkTypeUtilizationReadModel readModel(Map<String, LinkTypeTier> declared) {
        return new LinkTypeUtilizationReadModel(new LinkTypeGroupRegistry(
                List.of(contribution("fixture", declared)),
                LinkTypeGroupRegistry.OwnershipOracle.permissive()));
    }

    private static RetrievalControls off() {
        return RetrievalControls.defaults().withGraphExpand(true);
    }

    private static LinkTypeUtilizationRow row(LinkTypeUtilizationReport report, String type) {
        return report.rows().stream()
                .filter(r -> r.linkType().equals(type))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no census row for " + type));
    }

    @Nested
    @DisplayName("the five states are distinguishable")
    class States {

        @Test
        @DisplayName("'not measured' (-1) is not 'measured at zero' (0)")
        void unmeasuredIsNotZero() {
            Map<String, Integer> manifest = new LinkedHashMap<>();
            manifest.put("measured_at_zero", 0);

            LinkTypeUtilizationReport report = readModel(Map.of(
                    "measured_at_zero", LinkTypeTier.WEAK,
                    "never_mentioned", LinkTypeTier.WEAK))
                    .census(Set.of("measured_at_zero", "never_mentioned"), manifest, Set.of(),
                            Map.of(), false, "gen-1", off());

            assertThat(row(report, "measured_at_zero").producedCount()).isZero();
            assertThat(row(report, "never_mentioned").producedCount())
                    .as("a type the manifest never mentions was NOT measured; that is a different fact "
                            + "from a type it measured at zero")
                    .isEqualTo(-1);
        }

        @Test
        @DisplayName("lexical.* is EXCLUDED_BY_RULE, never counted as zero")
        void lexicalIsExcludedNotZero() {
            LinkTypeUtilizationReport report = readModel(Map.of())
                    .census(Set.of("lexical.binds_class"), Map.of("lexical.binds_class", 59),
                            Set.of(), Map.of("calls", 100), false, "gen-1", off());

            LinkTypeUtilizationRow r = row(report, "lexical.binds_class");
            assertThat(r.survivingState())
                    .as("the unrestricted aggregation excludes lexical.* by a shipped rule; printing 0 "
                            + "would be a measurement claim it never made")
                    .isEqualTo(LinkTypeUtilizationRow.SurvivingState.EXCLUDED_BY_RULE);
            assertThat(r.survivingCount()).isEqualTo(-1);
        }

        @Test
        @DisplayName("a truncated aggregation is reported as TRUNCATED, not as a total")
        void truncationIsReported() {
            LinkTypeUtilizationReport report = readModel(Map.of())
                    .census(Set.of("calls"), Map.of("calls", 54067), Set.of(),
                            Map.of("calls", 1000), true, "gen-1", off());

            assertThat(row(report, "calls").survivingState())
                    .as("a budget-bounded count is a floor; presenting it as a total is the lie")
                    .isEqualTo(LinkTypeUtilizationRow.SurvivingState.TRUNCATED);
        }

        @Test
        @DisplayName("produced > 0 with surviving == 0 is its own state")
        void producedButPrunedIsItsOwnState() {
            // On the two measured corpora roughly a third of emitted links never reach the graph
            // (110,010 -> 74,798 on openmrs; 258,797 -> 181,693 on fineract) and nothing today reports
            // WHICH types those are.
            LinkTypeUtilizationReport report = readModel(Map.of("pruned_away", LinkTypeTier.WEAK))
                    .census(Set.of("pruned_away"), Map.of("pruned_away", 866), Set.of(),
                            Map.of("other", 5), false, "gen-1", off());

            assertThat(row(report, "pruned_away").producedButNotSurviving()).isTrue();
            assertThat(report.producedButNotSurvivingCount()).isEqualTo(1);
        }

        @Test
        @DisplayName("producer-inactive is distinct from declared-count-0 and from undeclared")
        void producerInactiveIsItsOwnState() {
            LinkTypeUtilizationReport report = readModel(Map.of("declared_zero", LinkTypeTier.WEAK))
                    .census(Set.of("declared_zero"),
                            Map.of("declared_zero", 0),
                            Set.of("from_disabled_plugin"),
                            Map.of("seen_only_in_snapshot", 3),
                            false, "gen-1", off());

            assertThat(row(report, "from_disabled_plugin").producerInactive())
                    .as("a switched-off producer is a configuration fact, not an absence of edges")
                    .isTrue();
            assertThat(row(report, "declared_zero").producerInactive()).isFalse();
            assertThat(row(report, "seen_only_in_snapshot").undeclared()).isTrue();
            assertThat(row(report, "from_disabled_plugin").undeclared())
                    .as("inactive is not the same as undeclared — its plugin DOES declare it")
                    .isFalse();
        }

        @Test
        @DisplayName("the type universe is the union of all four sources")
        void universeSpansFourSources() {
            LinkTypeUtilizationReport report = readModel(Map.of("from_registry", LinkTypeTier.WEAK))
                    .census(Set.of("from_registry"), Map.of("from_manifest", 7),
                            Set.of("from_inactive"), Map.of("from_snapshot", 3),
                            false, "gen-1", off());

            assertThat(report.rows()).extracting(LinkTypeUtilizationRow::linkType)
                    .as("three sources alone would silently drop a disabled plugin's types entirely")
                    .containsExactly("from_inactive", "from_manifest", "from_registry", "from_snapshot");
        }

        @Test
        @DisplayName("every tier is present in the membership view, empty ones included")
        void emptyTiersAreListed() {
            Map<LinkTypeTier, Set<String>> membership =
                    readModel(Map.of("only_one", LinkTypeTier.CONFIG)).tierMembership();

            assertThat(membership).containsOnlyKeys(LinkTypeTier.values());
            assertThat(membership.get(LinkTypeTier.WEAK))
                    .as("an omitted tier is indistinguishable from an unknown one")
                    .isEmpty();
        }
    }

    @Nested
    @DisplayName("the consumed column and its sabotage leg")
    class ConsumedColumn {

        @Test
        @DisplayName("the empty consumer set is represented explicitly and drives the headline")
        void orphansAreCountedExplicitly() {
            LinkTypeUtilizationReport report = readModel(Map.of("nobody_follows_me", LinkTypeTier.CROSS_STACK))
                    .census(Set.of("nobody_follows_me", "calls"), Map.of(), Set.of(),
                            Map.of(), false, "gen-1", off());

            assertThat(row(report, "nobody_follows_me").followedBy()).isEmpty();
            assertThat(row(report, "nobody_follows_me").orphaned()).isTrue();
            assertThat(row(report, "calls").followedBy())
                    .as("calls is in the frozen appendix scope AND both packet tables")
                    .containsExactly("graph-appendix", "packet-understand", "packet-modify");
            assertThat(report.orphanCount()).isEqualTo(1);
        }

        // The sabotage leg (TQ-006 / SC-009) lives in retrieval-tests, NOT here. In this module the
        // ServiceLoader finds no plugins, so the appendix scope is empty and flipping the control
        // moves nothing — a sabotage cell here would assert against an inert consumer and pass for the
        // wrong reason. The final diff review caught exactly that. See
        // io.effective.retrieval.tests.CensusSabotageTest.

        @Test
        @DisplayName("the report names the posture its consumed column was computed under")
        void reportNamesItsPosture() {
            LinkTypeUtilizationReadModel model = readModel(Map.of());

            assertThat(model.census(Set.of(), Map.of(), Set.of(), Map.of(), false, "gen-1", off())
                    .semanticGroupExpand()).isFalse();
            assertThat(model.census(Set.of(), Map.of(), Set.of(), Map.of(), false, "gen-1",
                    off().withSemanticGroupExpand(true)).semanticGroupExpand())
                    .as("an ON reading and an OFF reading are different numbers about different "
                            + "configurations; a bare count would conflate them")
                    .isTrue();
        }
    }

    @Nested
    @DisplayName("report contract")
    class ReportContract {

        @Test
        @DisplayName("rows are sorted and the generation is named")
        void deterministicAndGenerationStamped() {
            LinkTypeUtilizationReport report = readModel(Map.of())
                    .census(Set.of("zeta", "alpha", "mid"), Map.of(), Set.of(), Map.of(),
                            false, "generation-abc", off());

            assertThat(report.rows()).extracting(LinkTypeUtilizationRow::linkType)
                    .containsExactly("alpha", "mid", "zeta");
            assertThat(report.generationId()).isEqualTo("generation-abc");
            assertThat(report.schema()).isEqualTo("er.link-type-utilization/1");
        }

        @Test
        @DisplayName("the unintentional-orphan headline nets out the deliberately excluded lexical pair")
        void unintentionalOrphansExcludeLexical() {
            LinkTypeUtilizationReport report = readModel(Map.of())
                    .census(Set.of("lexical.binds_class", "real_orphan"), Map.of(), Set.of(),
                            Map.of(), false, "gen-1", off());

            assertThat(report.orphanCount()).isEqualTo(2);
            assertThat(report.unintentionalOrphanCount())
                    .as("lexical.* is orphaned by a deliberate shipped rule and must not inflate the "
                            + "number an operator is meant to act on")
                    .isEqualTo(1);
        }
    }
}
