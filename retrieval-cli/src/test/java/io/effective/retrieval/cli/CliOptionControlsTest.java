package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.FlowExplanationQuery;
import io.effective.retrieval.core.api.model.GroupBy;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.TestScope;
import io.effective.retrieval.core.api.model.claims.ClaimPredicate;
import io.effective.retrieval.core.api.model.claims.ClaimReference;
import io.effective.retrieval.core.api.model.claims.FactClaim;
import io.effective.retrieval.core.runtime.explain.ExplainRelatedRequest;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Actual CLI dispatch must deliver supported controls and refuse controls it cannot honor. */
class CliOptionControlsTest {
    private static final String FROM = "java.method:app.OrderService.save";
    private static final String TO = "java.method:app.OrderRepository.persist";
    private final CliOptionProbe probe = new CliOptionProbe();

    static Stream<Arguments> unsupportedImpactControls() {
        return Stream.of(
                Arguments.of("--min-score", "0.25"),
                Arguments.of("--min-score", "0.8"),
                Arguments.of("--intermediate-kinds", ""),
                Arguments.of("--intermediate-kinds", "java.method"));
    }

    @ParameterizedTest(name = "impact refuses {0}={1}, including an explicit default")
    @MethodSource("unsupportedImpactControls")
    void unsupportedImpactControlsFailBeforeRetrieval(String option, String value) throws Exception {
        ImpactQuery baseline = (ImpactQuery) probe.accepted("impact", "impact", FROM).arguments().getFirst();
        assertThat(baseline.artifactId()).isEqualTo(FROM);
        assertThat(baseline.controls().minScore()).isEqualTo(0.25);
        assertThat(baseline.controls().intermediateKinds()).isEmpty();

        probe.rejected("Unknown option: " + option + " (command: impact)", "impact", FROM, option, value);
    }

    @Test
    void supportedImpactBoundsLinkFiltersCursorAndWidensReachTheQuery() throws Exception {
        ImpactQuery query = (ImpactQuery) probe.accepted("impact", "impact", FROM,
                "--link-types", "calls,tests", "--max-depth", "4", "--max-results", "7",
                "--max-response-size", "8192", "--cursor", "next-impact",
                "--include-lexical", "--include-mentions", "--include-may").arguments().getFirst();

        assertThat(query.artifactId()).isEqualTo(FROM);
        assertThat(query.cursor()).isEqualTo("next-impact");
        RetrievalControls controls = query.controls();
        assertThat(controls.allowedLinkTypes()).containsExactlyInAnyOrder("calls", "tests");
        assertThat(controls.maxDepth()).isEqualTo(4);
        assertThat(controls.maxResults()).isEqualTo(7);
        assertThat(controls.maxResponseSize()).isEqualTo(8192);
        assertThat(controls.includeLexical()).isTrue();
        assertThat(controls.includeMentions()).isTrue();
        assertThat(controls.includeMay()).isTrue();
        assertThat(controls.minScore()).isEqualTo(0.25);
        assertThat(controls.intermediateKinds()).isEmpty();
    }

    @Test
    void theSearchUsageSaysTheAnchorRowsGoBelowTheLeadingRow() {
        // Feature 481 (FR-006, SC-007): the usage text describes the insertion point the build serves.
        java.io.ByteArrayOutputStream err = new java.io.ByteArrayOutputStream();

        int exit = JavaRetrievalCli.execute(new String[] {"search"}, null,
                new java.io.PrintStream(new java.io.ByteArrayOutputStream()), new java.io.PrintStream(err));

        String usage = err.toString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(exit).isEqualTo(2);
        // Feature 483 Stage 2: the usage names the negation, the new default and the no-op alias.
        assertThat(usage).contains("[--no-subject-anchor]");
        assertThat(usage).contains("default ON since 483");
        assertThat(usage).contains("--subject-anchor is accepted as a no-op");
        assertThat(usage).contains("directly below the leading row of the lexical block");
        assertThat(usage).doesNotContain("head of the lexical block");
    }

    @Test
    void searchDeliversNonDefaultFiltersScoresAndExpansionControls() throws Exception {
        var call = probe.accepted("searchForAgent", "search", "OrderService", "--module", "billing",
                "--kind", "java.method,java.class", "--producer", "java", "--required", "save,order",
                "--prohibited", "obsolete", "--test-scope", "prod", "--path", "src/**",
                "--min-score", "0.6", "--min-confidence", "inferred", "--phase", "bm25,graph",
                "--max-results", "7", "--max-response-size", "8192", "--detailLevel", "full",
                "--include-fuzzy", "--impl-expand", "--recall-floor", "--no-role-demote",
                "--collapse-members", "--member-seed", "--subject-anchor", "--include-mentions",
                "--include-may", "--appendix-placement", "trailing", "--tie-break", "alphabetical",
                "--appendix-window", "additive", "--query-mode", "verbatim", "--group-by", "file",
                "--cursor", "next-search");
        RetrievalControls controls = (RetrievalControls) call.arguments().get(3);

        assertThat(call.arguments()).containsExactly("OrderService", null, "billing", controls, "next-search");
        assertThat(controls.minScore()).isEqualTo(0.6);
        assertThat(controls.minConfidence()).isEqualTo(Confidence.INFERRED);
        assertThat(controls.phaseFilter()).containsExactlyInAnyOrder(MatchPhase.BM25, MatchPhase.GRAPH);
        assertThat(controls.maxResults()).isEqualTo(7);
        assertThat(controls.maxResponseSize()).isEqualTo(8192);
        assertThat(controls.detailLevel()).isEqualTo(DetailLevel.FULL);
        assertThat(controls.queryFilters().kindFilter()).containsExactlyInAnyOrder("java.method", "java.class");
        assertThat(controls.queryFilters().producerFilter()).containsExactly("java");
        assertThat(controls.queryFilters().requiredTokens()).containsExactlyInAnyOrder("save", "order");
        assertThat(controls.queryFilters().prohibitedTokens()).containsExactly("obsolete");
        assertThat(controls.queryFilters().testScope()).isEqualTo(TestScope.PROD);
        assertThat(controls.queryFilters().pathFilter()).containsExactly("src/**");
        assertThat(controls.includeFuzzyMatches()).isTrue();
        assertThat(controls.graphExpand()).isTrue();
        assertThat(controls.implExpand()).isTrue();
        assertThat(controls.recallFloor()).isTrue();
        assertThat(controls.roleDemote()).isFalse();
        assertThat(controls.collapseMembers()).isTrue();
        assertThat(controls.subjectSeed()).isTrue();
        assertThat(controls.memberSeed()).isTrue();
        assertThat(controls.subjectAnchor()).isTrue();
        assertThat(controls.includeMentions()).isTrue();
        assertThat(controls.includeMay()).isTrue();
        assertThat(controls.appendixPlacement()).isEqualTo("trailing");
        assertThat(controls.tieBreak()).isEqualTo("alphabetical");
        assertThat(controls.appendixWindow()).isEqualTo("additive");
        assertThat(controls.queryMode()).isEqualTo("verbatim");
        assertThat(controls.groupBy()).isEqualTo(GroupBy.FILE);
    }

    static Stream<Arguments> searchCompatibilityPostures() {
        return Stream.of(
                Arguments.of("omitted", new String[0], true, true),
                Arguments.of("affirmatives", new String[]{"--graph-expand", "--subject-seed"}, true, true),
                Arguments.of("graph negated", new String[]{"--no-graph-expand"}, false, true),
                Arguments.of("subject negated", new String[]{"--no-subject-seed"}, true, false),
                Arguments.of("affirmative then negative", new String[]{"--graph-expand", "--subject-seed",
                        "--no-graph-expand", "--no-subject-seed"}, false, false),
                Arguments.of("negative then affirmative", new String[]{"--no-graph-expand", "--no-subject-seed",
                        "--graph-expand", "--subject-seed"}, false, false));
    }

    @ParameterizedTest(name = "search compatibility: {0}")
    @MethodSource("searchCompatibilityPostures")
    void searchAffirmativesPreserveDefaultsAndNegationWinsInEitherOrder(
            String name, String[] flags, boolean graph, boolean subject) throws Exception {
        var call = probe.accepted("searchForAgent", append(new String[]{"search", "OrderService"}, flags));
        RetrievalControls controls = (RetrievalControls) call.arguments().get(3);
        assertThat(controls.graphExpand()).as(name).isEqualTo(graph);
        assertThat(controls.subjectSeed()).as(name).isEqualTo(subject);
    }

    @ParameterizedTest
    @ValueSource(strings = {"--graph-expand", "--subject-seed"})
    void searchCompatibilityAffirmativesAreNotGlobalOptions(String flag) throws Exception {
        probe.accepted("get", "get", FROM);
        probe.rejected("Unknown option: " + flag + " (command: get)", "get", FROM, flag);
    }

    @Test
    void recognizedSearchOptionsKeepTheirExistingInvalidValueFallbacks() throws Exception {
        var call = probe.accepted("searchForAgent", "search", "OrderService",
                "--test-scope", "bogus", "--min-confidence", "bogus", "--phase", "exact,bogus",
                "--query-mode", "custom-fallback");
        RetrievalControls controls = (RetrievalControls) call.arguments().get(3);
        assertThat(call.arguments()).containsExactly("OrderService", null, null, controls, null, true, true, true);
        assertThat(controls.queryFilters().testScope()).isEqualTo(TestScope.ANY);
        assertThat(controls.minConfidence()).isNull();
        assertThat(controls.phaseFilter()).containsExactly(MatchPhase.EXACT);
        assertThat(controls.queryMode()).isEqualTo("custom-fallback");
    }

    @Test
    void flowControlsReachTheQueryAndResultsOverrideThePathAliasInEitherOrder() throws Exception {
        for (String[] bounds : List.of(new String[]{"--max-paths", "2", "--max-results", "7"},
                new String[]{"--max-results", "7", "--max-paths", "2"})) {
            var call = probe.accepted("explainFlow", append(new String[]{"explain", FROM,
                    "--max-hops", "6", "--min-score", "0.45", "--max-response-size", "8192"}, bounds));
            FlowExplanationQuery query = (FlowExplanationQuery) call.arguments().getFirst();
            assertThat(query.entryArtifactId()).isEqualTo(FROM);
            assertThat(query.controls().maxHops()).isEqualTo(6);
            assertThat(query.controls().maxDepth()).isEqualTo(6);
            assertThat(query.controls().minScore()).isEqualTo(0.45);
            assertThat(query.controls().maxResponseSize()).isEqualTo(8192);
            assertThat(query.controls().maxResults()).isEqualTo(7);
        }
        var alias = probe.accepted("explainFlow", "explain", FROM, "--max-paths", "2");
        assertThat(((FlowExplanationQuery) alias.arguments().getFirst()).controls().maxResults()).isEqualTo(2);
    }

    @Test
    void relatedExplanationKeepsItsStyleDirectionAndIndependentBounds() throws Exception {
        var call = probe.accepted("explainRelated", "explain", FROM, TO, "--style", "summary",
                "--direction", "reverse", "--max-depth", "4", "--max-paths", "2");
        assertThat(call.arguments()).containsExactly(new ExplainRelatedRequest(FROM, TO, "summary", 2, 4, "reverse"));
    }

    @Test
    void recommendationOmissionKeepsExtendedDefaultAndAllArtifactPositionals() throws Exception {
        var call = probe.accepted("recommendTests", "recommend-tests", FROM, TO);
        assertThat(call.arguments()).containsExactly(List.of(FROM, TO), true, 0);
    }

    static Stream<Arguments> supportedNegationSpellings() {
        return Stream.of(
                Arguments.of("bare", new String[]{"--no-extended"}, 0),
                Arguments.of("explicit true", new String[]{"--no-extended", "true"}, 0),
                Arguments.of("bare before option", new String[]{"--no-extended", "--max-tests-per-tier", "2"}, 2),
                Arguments.of("true before option", new String[]{"--no-extended", "true", "--max-tests-per-tier", "2"}, 2),
                Arguments.of("valid duplicates", new String[]{"--no-extended", "--max-tests-per-tier", "3",
                        "--no-extended", "true", "--max-tests-per-tier", "2"}, 2));
    }

    @ParameterizedTest(name = "recommendation negation: {0}")
    @MethodSource("supportedNegationSpellings")
    void noExtendedSpellingsDisableExtendedWithoutSwallowingTheNextOption(
            String name, String[] options, int expectedBound) throws Exception {
        var baseline = probe.accepted("recommendTests", "recommend-tests", FROM);
        assertThat(baseline.arguments()).containsExactly(List.of(FROM), true, 0);
        var call = probe.accepted("recommendTests", append(new String[]{"recommend-tests", FROM}, options));
        assertThat(call.arguments()).as(name).containsExactly(List.of(FROM), false, expectedBound);
    }

    @ParameterizedTest
    @ValueSource(strings = {"false", "TRUE", "1", "yes", "-1", ""})
    void nonLiteralTrueValuesFailBeforeRecommendation(String value) throws Exception {
        var baseline = probe.accepted("recommendTests", "recommend-tests", FROM, "--no-extended", "true");
        assertThat(baseline.arguments()).containsExactly(List.of(FROM), false, 0);
        probe.rejected("Invalid value for --no-extended: " + value + " (expected literal true or no value)",
                "recommend-tests", FROM, "--no-extended", value);
    }

    @Test
    void invalidEarlierNegationCannotBeHiddenByALaterValidDuplicate() throws Exception {
        probe.accepted("recommendTests", "recommend-tests", FROM, "--no-extended", "true");
        probe.rejected("Invalid value for --no-extended: false (expected literal true or no value)",
                "recommend-tests", FROM, "--no-extended", "false", "--no-extended", "true");
    }

    static Stream<Arguments> inlineClaims() {
        return Stream.of(
                Arguments.of(new String[]{"--predicate", "has-kind", "--subject", FROM, "--kind", "java.method"},
                        new FactClaim(ClaimPredicate.HAS_KIND, ClaimReference.of(FROM), null, null,
                                List.of(), "java.method", null, null)),
                Arguments.of(new String[]{"--predicate", "links", "--subject", FROM, "--object", TO,
                        "--edge-type", "calls"}, new FactClaim(ClaimPredicate.LINKS, ClaimReference.of(FROM),
                        ClaimReference.of(TO), "calls", List.of(), null, null, null)),
                Arguments.of(new String[]{"--predicate", "reaches", "--subject", FROM, "--object", TO,
                        "--max-hops", "3"}, new FactClaim(ClaimPredicate.REACHES, ClaimReference.of(FROM),
                        ClaimReference.of(TO), null, List.of(), null, null, 3)),
                Arguments.of(new String[]{"--predicate", "lives-in-layer", "--subject", FROM,
                        "--value", "service"}, new FactClaim(ClaimPredicate.LIVES_IN_LAYER,
                        ClaimReference.of(FROM), null, null, List.of(), null, "service", null)));
    }

    @ParameterizedTest(name = "inline claim {1}")
    @MethodSource("inlineClaims")
    void inlineClaimFieldsReachTheFacade(String[] options, FactClaim expected) throws Exception {
        var call = probe.accepted("checkFacts", append(new String[]{"check-facts"}, options));
        assertThat(call.arguments()).containsExactly(List.of(expected));
    }

    @Test
    void claimsFileKeepsBatchOrderAndTypedReferenceFields(@TempDir Path directory) throws Exception {
        Path claimsFile = directory.resolve("claims.json");
        Files.writeString(claimsFile, """
                [
                  {"predicate":"has-kind","subject":{"ref":"OrderService","kind":"java.class"},
                   "kind":"java.class"},
                  {"predicate":"reaches","subject":{"ref":"OrderService"},
                   "object":{"ref":"OrderRepository"},"edgeTypes":["calls","tests"],"maxHops":3}
                ]
                """);
        var call = probe.accepted("checkFacts", "check-facts", "--claims", claimsFile.toString(), "--fail-on-refuted");
        assertThat(call.arguments()).containsExactly(List.of(
                new FactClaim(ClaimPredicate.HAS_KIND, ClaimReference.of("OrderService", "java.class"),
                        null, null, List.of(), "java.class", null, null),
                new FactClaim(ClaimPredicate.REACHES, ClaimReference.of("OrderService"),
                        ClaimReference.of("OrderRepository"), null, List.of("calls", "tests"), null, null, 3)));
    }

    private static String[] append(String[] prefix, String... suffix) {
        String[] result = Arrays.copyOf(prefix, prefix.length + suffix.length);
        System.arraycopy(suffix, 0, result, prefix.length, suffix.length);
        return result;
    }
}
