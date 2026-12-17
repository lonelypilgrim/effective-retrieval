package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.index.CoverageVerdictEvaluator;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 345 (T068a) — FR-031's mandatory consumer inventory. The spec demands this test in so many
 * words: <i>"A test MUST pin that every existing freshness consumer either handles {@code INVALID}
 * explicitly or fails closed on it; a consumer that silently treats {@code INVALID} as usable is a
 * defect this feature must find, not tolerate."</i>
 *
 * <p><b>The re-derivation is the whole value of this file.</b> An inventory test that hardcodes a list
 * it never re-derives goes stale on the first new consumer and then certifies a hole — it reports green
 * about a codebase that no longer exists. So {@link #reDerivedSites()} re-runs research D26's own
 * enumerating scan on every build and the first cell fails if the scan and the pin disagree in either
 * direction.
 *
 * <h2>Why this file was rewritten after the final review (C2)</h2>
 *
 * <p>The first version keyed the derivation by <i>(file, trimmed predicate text)</i> into a
 * {@code Set}. {@code McpRetrievalFacade} contained one identical not-FRESH load guard at three
 * separate places, and a set COLLAPSED all three into one element. Two of the three were widened to
 * admit {@code INVALID}; the third — the
 * {@code switchProject} bind gate, the only route by which an MCP client binds a project — was not, and
 * the pin still matched, so the inventory reported "closed" over a live regression in which every
 * demoted generation became unbindable and every read surface answered {@code not_indexed}. The
 * companion cell then asserted that the surviving entry must NOT mention {@code INVALID}, i.e. it
 * actively required the defect to stay. A completeness claim whose closure mechanism cannot observe the
 * thing it claims to close is worse than no claim at all.
 *
 * <p>The derivation is therefore a MULTISET per file: three physically distinct sites are three
 * elements, and the pin has to name all three. Identity is still (file, predicate text) rather than
 * {@code file:line} — a line-keyed pin fails on every edit to an unrelated method above it and would
 * be relaxed rather than fixed — but multiplicity is now part of the identity, so no number of
 * identical sites can hide behind one another. Line numbers are carried for DIAGNOSIS only, printed in
 * the failure message, never compared.
 *
 * <p>{@link #theReDerivationSeesTwoIdenticalSitesAsTwo()} is the falsification cell: it feeds the
 * comparison a derivation with one extra occurrence and proves the comparison reports it — and proves
 * the superseded set-keyed shape would not have.
 *
 * <h2>Why it was amended again after review round 2</h2>
 *
 * <p>The multiset fixed enumeration and left the real hole open: this file <b>listed</b>
 * {@code McpRetrievalFacade}'s {@code ensureAutoBound} bind gate — {@code if ("FRESH".equals(
 * loaded.freshness())) {} — as an accepted entry, and no cell anywhere asserted what that site does
 * with {@code INVALID}. It is a POSITIVE gate whose not-fresh arm silently leaves the facade unbound,
 * so "fails closed" is not benign there: it is the route the default MCP tool tier binds through
 * (neither {@code manage_project_index} nor {@code switch_project} is registered at Core tier), and an
 * {@code INVALID} generation was therefore unreachable over MCP entirely. The test whose whole purpose
 * is exhaustiveness enumerated the defect twice and certified it twice.
 *
 * <p>The lesson is that pinning predicate TEXT is not pinning BEHAVIOUR. Two changes follow from it:
 * the entry is gone rather than exempted (the gate now calls the shared predicate),
 * {@link #everyBindThatFollowsAStoredIndexLoadRoutesThroughTheSharedPredicate()} keys on the
 * {@code loadStoredIndex} PRODUCER so a gate written with a predicate nobody greps for is still caught,
 * and the behavioural discharge lives where it can actually run — {@code InvalidGenerationIsBindableMcpTest}
 * in {@code retrieval-mcp}, on the production {@code withRuntimeFactory} wiring. A source-text cell in
 * this module cannot bind a project, and must never again be what a bind claim rests on.
 *
 * <h2>Why it was widened again after review round 3</h2>
 *
 * <p>The derivation scanned for {@code "FRESH"} literals ONLY, while the claim above says <i>every</i>
 * freshness consumer. Those are not the same population: it could not see {@code "CURRENT"},
 * {@code "INCOMPATIBLE"}, {@code "NOT_INDEXED"} or {@code "FAILED"} comparisons — sixteen further sites,
 * including {@code McpRetrievalFacade}'s {@code diagnoseUnbound}, the site round 2 had itself named as
 * invisible to a FRESH grep and then left unlisted. Hand-checking found no live defect behind any of
 * them, which is precisely how a narrow scan keeps feeling adequate; but a completeness claim whose
 * closure mechanism cannot observe half its population is the shape that let two Criticals through, and
 * this file exists to be that mechanism. The scan now covers every aggregate token
 * ({@link #AGGREGATE_TOKENS}) and the pin names each site; the claim is unchanged because it is now
 * true. The three sites the widening newly exposed as needing a stated disposition have behavioural
 * cells of their own rather than a note.
 *
 * <h2>Why the FILE SET was widened after review round 4</h2>
 *
 * <p>Round 3 widened the token set and left the file set at four {@code src/main/java} trees. The
 * strictest freshness consumer in this repo is not written in Java: it is a JSON-Schema {@code enum} in
 * {@code retrieval-mcp/src/main/resources/mcp/tools/*.schema.json} — a hard validation predicate over
 * the value, published to every client and served verbatim by {@code get_tool_docs}. Round 3's own
 * change put {@code INVALID} on {@code manage_project_index}'s {@code state} and {@code freshness}
 * fields and on {@code manage_snapshot}'s {@code freshness}, all three of which declared closed enums
 * that denied it, and this file could not see any of them. Same failure shape as the three prior
 * Criticals, one directory over — and the round-3 javadoc's own sentence applies unchanged: a
 * completeness claim whose closure mechanism cannot observe half its population is worse than no claim
 * at all.
 *
 * <p>The schema resources are therefore part of the derived population
 * ({@link #reDerivedSchemaEnums()}), pinned by exact declared token list so a published freshness
 * vocabulary cannot change in either direction without being re-stated here. The EMISSION half — that
 * what the tools put on the wire is a member of what they declare — is not assertable from this module
 * (it needs a gateway); it lives in {@code PublishedFreshnessEnumEmissionTest} in {@code retrieval-mcp},
 * which drives the real gateway over three postures and an export/import round trip.
 */
class InvalidFreshnessConsumerInventoryTest {

    private static final String INVALID = "INVALID";

    /** The production source trees any freshness consumer can live in. */
    private static final List<String> MODULES =
            List.of("retrieval-core-runtime", "retrieval-mcp", "retrieval-cli", "retrieval-core-api");

    /**
     * ROUND 3 — every token the aggregate field can hold, not just {@code "FRESH"}.
     *
     * <p>The round-2 derivation kept a line only if it contained {@code "FRESH"}. That is a scan for
     * consumers written one particular way, published under a claim about ALL of them, and it was blind
     * to {@code McpRetrievalFacade}'s {@code "INCOMPATIBLE".equals(loaded.freshness())} — the very site
     * round 2 had itself flagged as invisible to a FRESH grep — to
     * {@code AgentSearchReadModel}'s two {@code "CURRENT"} comparisons, and to the five
     * {@code "FAILED".equalsIgnoreCase(status.freshness())} exit-code decisions in the CLI and the two
     * snapshot tools. None turned out to be a live defect, which is exactly why the narrow scan felt
     * safe; an overstated completeness claim is what let two Criticals through, so the derivation is
     * widened to match the claim rather than the claim quietly narrowed to match the derivation.
     *
     * <p>{@code "INDEXING"} is included because {@code McpRetrievalFacade} mints it as an aggregate value
     * of its own: a token this feature has no opinion about is still a token some consumer may compare.
     */
    private static final List<String> AGGREGATE_TOKENS = List.of(
            "FRESH", "CURRENT", "STALE", "PARTIAL", "INVALID", "FAILED", "INCOMPATIBLE", "NOT_INDEXED",
            "INDEXING");

    /**
     * The closed inventory, re-stated as (file → predicate texts, WITH multiplicity). Every entry is
     * either handled explicitly by a cell below, or compares the served token against a literal that is
     * not {@code "INVALID"} — so {@code INVALID} takes that comparison's non-matching arm, and the notes
     * here record which arm that is.
     */
    private static final Map<String, List<String>> PINNED_INVENTORY = pinned();

    private static Map<String, List<String>> pinned() {
        Map<String, List<String>> map = new LinkedHashMap<>();
        // The two raw-field comparisons. callbacks.freshness() is the in-memory CURRENT/STALE/NOT_INDEXED
        // vocabulary, NOT the aggregate — it can never hold INVALID, which is a status() value. Asserted
        // behaviourally by searchArtifactsNeverCallsAnInvalidGenerationStale.
        map.put("AgentSearchReadModel.java", List.of(
                "if (!\"CURRENT\".equals(callbacks.freshness())) {",
                "if (!\"CURRENT\".equals(freshness) && !\"NOT_INDEXED\".equals(freshness)) {"));
        // The ONE shared load/bind gate, plus the graph-expansion gate added in round 3. Both handled
        // explicitly: theSharedLoadGateAdmitsInvalid... and
        // theExpansionGatePredicateAdmitsOnlyWhatWouldHaveBeenFreshButForCoverage (in the graph-expand
        // suite, where a behavioural cell can actually run an expansion).
        map.put("CoverageVerdictEvaluator.java", List.of(
                "return \"FRESH\".equals(freshness) || INVALID.equals(freshness);",
                "if (\"FRESH\".equals(freshness)) {"));
        // FR-032 publish-never-refuse: an INVALID generation is not FAILED, so these report ok/exit OK.
        // Recorded as a decision by theOperationalOkFlagsTreatInvalidAsPublishedNotFailed.
        map.put("ExportSnapshotTool.java", List.of(
                "boolean ok = !\"FAILED\".equalsIgnoreCase(status.freshness());"));
        map.put("GraphQueryReadModel.java", List.of(
                "if (!wired || \"NOT_INDEXED\".equals(currentStatus.freshness())) {"));
        map.put("ImpactReadModel.java", List.of(
                "if (!callbacks.isWired() || \"NOT_INDEXED\".equals(currentStatus.freshness())) {"));
        // Feature 531: the multi-origin path's not-indexed gate. INVALID is not NOT_INDEXED, so it takes the
        // indexed arm exactly as the single-origin ImpactReadModel gate above does.
        map.put("MultiOriginImpact.java", List.of(
                "if (!callbacks.isWired() || \"NOT_INDEXED\".equals(status.freshness())) {"));
        map.put("ImportSnapshotTool.java", List.of(
                "boolean ok = !\"FAILED\".equalsIgnoreCase(status.freshness());"));
        // Feature 533: the producing commands (index, reindex, snapshot import) now share ONE exit rule,
        // exitFor, whose FAILED arm is the first line below and whose degraded arm goes through
        // DegradationCauses.isDegraded (pinned under that file). The read-only `status` command keeps its
        // two HEAD decisions, the last two lines.
        map.put("JavaRetrievalCli.java", List.of(
                "if (\"FAILED\".equalsIgnoreCase(status.freshness())) {",
                "payload.put(\"ok\", !\"FAILED\".equalsIgnoreCase(status.freshness()));",
                "return \"FAILED\".equalsIgnoreCase(status.freshness()) ? FAILURE : OK;"));
        // Feature 533: the degraded predicate. It names INVALID explicitly; the cell on the operational
        // ok flags asserts what it does with it.
        map.put("DegradationCauses.java", List.of(
                "return \"PARTIAL\".equals(freshness) || \"INVALID\".equals(freshness);"));
        map.put("ManifestFreshnessProbe.java", List.of(
                "&& (\"FRESH\".equals(status.freshness()) || allowCoverageDemotion"));
        map.put("McpRetrievalFacade.java", List.of(
                // NOT_INDEXED comparisons: INVALID is not NOT_INDEXED, so it takes the indexed arm, which
                // is what makes a demoted generation readable rather than reported as absent.
                "\"NOT_INDEXED\".equals(result.freshness())",
                // diagnoseUnbound. Round 2 flagged this as the site a FRESH-only grep cannot see; it is
                // now enumerated. INVALID takes the else arm, and since round 2 an INVALID generation
                // BINDS, so this classifier is not reached for it at all.
                "if (\"INCOMPATIBLE\".equals(loaded.freshness())) {",
                "if (activeProjectRoot != null || !\"NOT_INDEXED\".equals(freshness)",
                // The job-state -> aggregate mint. A SUCCEEDED job's aggregate is re-derived from the
                // persisted generation downstream; nothing here can mint INVALID and nothing needs to.
                "case ACCEPTED, RUNNING -> \"INDEXING\";",
                "case SUCCEEDED, REUSED -> \"FRESH\";",
                "case FAILED -> \"FAILED\";",
                "case STALE_LOCK -> \"STALE\";",
                "case INCOMPATIBLE -> \"INCOMPATIBLE\";",
                "case NOT_INDEXED -> \"NOT_INDEXED\";",
                "&& !\"FAILED\".equals(status.freshness())",
                "case \"NOT_INDEXED\" -> \"NOT_INDEXED\";",
                "case \"STALE\" -> \"FAILED\";",
                // The STALE_LOCK manifest-recoverability gate. NOT a load gate; see the comment there.
                "if (!\"FRESH\".equals(manifestStatus.freshness()) || !GenerationPublication.inspect(root).reusable()"));
        // Operator indexing cannot publish on INVALID. BehaviorCommandTest.operatorRequiresAnIdenticalFreshPublication.
        map.put("BehaviorCommand.java", List.of(
                "if (!\"FRESH\".equals(freshness) || observed==null || !observed.equals(loaded))"));
        // A project session with INVALID health withholds both generation and observation.
        // AgentProjectTest.unverifiableStatesCannotIssueObservations exercises this path.
        map.put("AgentProject.java", List.of(
                "boolean fresh = matches && \"SUCCEEDED\".equals(status.state()) && \"FRESH\".equals(status.freshness());",
                "if (matches && \"STALE\".equals(status.freshness())) result.put(\"freshness\", \"STALE\");"));
        // A companion proof requires a fresh publication. INVALID takes the refusal path.
        map.put("IncomingEvidence.java", List.of(
                "&& generation.equals(status.graphGenerationId()) && \"FRESH\".equals(status.freshness()));"));
        map.put("RetrievalService.java", List.of(
                "if (!\"FAILED\".equals(importResult.freshness())) {",
                // Feature 533: indexProject applies 337's plausibility verdict unless the run FAILED. The
                // value compared is the raw manifest state (FRESH/PARTIAL/FAILED), before 345's coverage
                // aggregate is applied, so INVALID cannot reach this comparison.
                "if (!\"FAILED\".equals(state)) {",
                "if (\"FRESH\".equals(state)) {",
                "if (\"FRESH\".equals(currentStatus.freshness())) {",
                // A completed import keeps its aggregate, including INVALID. Only a refused candidate
                // falls through to a local build. A publication or I/O failure stays visible.
                "if (\"FAILED\".equals(importResult.freshness()) && importResult.diagnostics().stream().noneMatch(d ->",
                "if (!\"FRESH\".equals(state)) {",
                "if (\"NOT_INDEXED\".equals(status.freshness())) {",
                "if (!\"FRESH\".equals(status.freshness()) && !driftDetectedOnLoad && !invalidDemoted) {",
                "if (!isWired() || \"NOT_INDEXED\".equals(currentStatus.freshness())) {",
                "if (!isWired() || \"NOT_INDEXED\".equals(currentStatus.freshness())) {",
                "if (\"NOT_INDEXED\".equals(currentStatus.freshness())) {",
                "if (!\"FRESH\".equals(currentStatus.freshness())",
                // impactFreshness. INVALID has an arm of its own further down the switch, asserted by
                // theOneValueMappingSwitchHandlesInvalidExplicitly; these three map other tokens.
                "case \"FRESH\", \"CURRENT\" -> GenerationFreshnessState.CURRENT;",
                "case \"STALE\" -> GenerationFreshnessState.STALE;",
                "case \"PARTIAL\" -> GenerationFreshnessState.PARTIAL;",
                // The raw-field vocabulary again (see AgentSearchReadModel above).
                "if (\"CURRENT\".equals(freshness) || \"NOT_INDEXED\".equals(freshness)) {"));
        map.put("TraverseReadModel.java", List.of(
                "if (\"NOT_INDEXED\".equals(s.freshness())) {",
                "if (!\"FRESH\".equals(s.freshness()) && !callbacks.driftDetectedOnLoad() && !implausible"));
        return Map.copyOf(map);
    }

    /** One physical occurrence of an aggregate-token comparison in production source. */
    private record Site(String file, int line, String text) {
    }

    /**
     * The published-schema half of the population, keyed by {@code file :: json-pointer} and pinned by
     * the EXACT declared token list. A closed {@code enum} over freshness tokens is a consumer in the
     * strongest sense — it decides whether a response is valid at all — so a change to one has to be
     * re-stated here, in either direction.
     *
     * <p>The last column of each comment is the disposition w.r.t. {@code INVALID} and its evidence.
     */
    private static final Map<String, List<String>> PINNED_SCHEMA_ENUMS = pinnedSchemaEnums();

    private static Map<String, List<String>> pinnedSchemaEnums() {
        Map<String, List<String>> map = new LinkedHashMap<>();
        // DECLARES INVALID — emission demonstrated on the wire by PublishedFreshnessEnumEmissionTest.
        // `state` falls back to the freshness aggregate whenever there is no async job (McpServerMain's
        // `status.state() == null ? status.freshness() : status.state()`), so its enum is the union of
        // both vocabularies. Only INVALID is 345's; the other five freshness tokens were undeclared
        // before this feature existed.
        map.put("manage_project_index.schema.json :: /outputSchema/oneOf/0/properties/state/enum", List.of(
                "ACCEPTED", "RUNNING", "SUCCEEDED", "REUSED", "FAILED", "STALE_LOCK", "NOT_INDEXED",
                "INCOMPATIBLE", "FRESH", "STALE", "CURRENT", "PARTIAL", "INVALID"));
        map.put("manage_project_index.schema.json :: /outputSchema/oneOf/0/properties/freshness/enum", List.of(
                "FRESH", "STALE", "FAILED", "CURRENT", "NOT_INDEXED", "INDEXING", "PARTIAL",
                "INCOMPATIBLE", "INVALID"));
        // action=import reports the freshness of the BOUND generation (importSnapshot returns the
        // loadStoredIndex result, which routes through status()), so it carries the full aggregate.
        map.put("manage_snapshot.schema.json :: /outputSchema/properties/freshness/enum", List.of(
                "FRESH", "STALE", "FAILED", "CURRENT", "NOT_INDEXED", "INDEXING", "PARTIAL",
                "INCOMPATIBLE", "INVALID", "null"));
        // DECLARES INVALID — feature 523. Every trace family carries the GenerationFreshnessState its
        // TraceContext took from RetrievalService.impactFreshness, which passes INVALID through; a trace on an
        // index whose last rebuild covered nothing serves freshnessState INVALID on the no-rows branch, for
        // both directions (TraceBoundaryFlowSchemaTest.invalidFreshnessIsServedOnTheNoRowsBranch).
        for (int branch : new int[] {0, 2, 3}) {
            map.put("trace_boundary_flow.schema.json :: /outputSchema/oneOf/" + branch
                    + "/properties/freshnessState/enum",
                    List.of("CURRENT", "NOT_INDEXED", "STALE", "PARTIAL", "INCOMPATIBLE", "INVALID"));
        }
        // DECLARES INVALID — feature 533 (FR-007). The two generation-backed search tools add freshness only
        // when the served status is PARTIAL or INVALID, and leave the key out otherwise, so the enum is exactly
        // the degraded pair. Emission on the wire: SearchDegradedStateTest (retrieval-tests) serves both tools
        // over a COVERAGE_VIOLATION (INVALID) fixture and the PARTIAL fixtures.
        map.put("search_artifacts.schema.json :: /outputSchema/oneOf/0/properties/freshness/enum",
                List.of("PARTIAL", "INVALID"));
        map.put("structural_search.schema.json :: /outputSchema/properties/freshness/enum",
                List.of("PARTIAL", "INVALID"));
        // DOES NOT declare INVALID, deliberately. Both are GenerationFreshnessState-valued rather than
        // aggregate-valued, and no producer of either can select the new member: IndexingValidationSummary
        // is built in exactly two places (RetrievalService.validationSummary and
        // ManifestValidationSummaryMapper) and both hard-code CURRENT, and AssembleReviewContextService's
        // envelope passes only CURRENT or NOT_INDEXED. Widening a declaration to admit a value nothing can
        // emit is not the fix this review asked for; the pin is, because it forces the emission question
        // to be answered again the moment either list changes.
        map.put("manage_project_index.schema.json "
                + ":: /outputSchema/oneOf/0/properties/validationSummary/properties/freshness/enum",
                List.of("CURRENT", "NOT_INDEXED", "STALE", "PARTIAL", "INCOMPATIBLE"));
        map.put("assemble_review_context.schema.json :: /outputSchema/properties/meta/properties/"
                + "freshness/enum", List.of("CURRENT", "NOT_INDEXED", "STALE", "PARTIAL", "INCOMPATIBLE"));
        return Map.copyOf(map);
    }

    /** The enums a surface demonstrably serves {@code INVALID} on (the trace three since feature 523). */
    private static final Set<String> MUST_DECLARE_INVALID = Set.of(
            "manage_project_index.schema.json :: /outputSchema/oneOf/0/properties/state/enum",
            "manage_project_index.schema.json :: /outputSchema/oneOf/0/properties/freshness/enum",
            "manage_snapshot.schema.json :: /outputSchema/properties/freshness/enum",
            "trace_boundary_flow.schema.json :: /outputSchema/oneOf/0/properties/freshnessState/enum",
            "trace_boundary_flow.schema.json :: /outputSchema/oneOf/2/properties/freshnessState/enum",
            "trace_boundary_flow.schema.json :: /outputSchema/oneOf/3/properties/freshnessState/enum",
            "search_artifacts.schema.json :: /outputSchema/oneOf/0/properties/freshness/enum",
            "structural_search.schema.json :: /outputSchema/properties/freshness/enum");

    // ===== the re-derivation =====

    @Test
    void theInventoryIsClosedAndReDerivedRatherThanRemembered() {
        List<Site> sites = reDerivedSites();

        assertThat(mismatches(PINNED_INVENTORY, byFile(sites)))
                .as("FR-031's freshness-consumer inventory disagrees with the source tree.%n"
                        + "Decide what each unlisted site does with INVALID (handle it, or fail closed on "
                        + "it), assert that below, and update PINNED_INVENTORY — do not delete this "
                        + "assertion, and do not collapse duplicates.%nDerived sites:%n%s",
                        render(sites))
                .isEmpty();
    }

    /**
     * The falsification cell. The superseded derivation keyed distinct sites by trimmed text into a
     * {@code Set}, so a second, UNGUARDED copy of an already-pinned predicate was invisible — which is
     * exactly how the {@code switchProject} bind gate shipped un-widened under a green inventory. This
     * proves the replacement sees it, and that the superseded shape did not.
     */
    @Test
    void theReDerivationSeesTwoIdenticalSitesAsTwo() {
        Map<String, List<String>> pinnedOneSite =
                Map.of("Facade.java", List.of("if (!\"FRESH\".equals(loaded.freshness())) {"));
        List<Site> withANewUnguardedSite = List.of(
                new Site("Facade.java", 100, "if (!\"FRESH\".equals(loaded.freshness())) {"),
                new Site("Facade.java", 242, "if (!\"FRESH\".equals(loaded.freshness())) {"));

        assertThat(mismatches(pinnedOneSite, byFile(withANewUnguardedSite)))
                .as("a second, unlisted occurrence of an already-pinned predicate MUST be reported")
                .isNotEmpty();

        // ...and the shape this replaced could not tell the two apart at all.
        Set<String> collapsedByTheOldKeying = new TreeSet<>();
        withANewUnguardedSite.forEach(site -> collapsedByTheOldKeying.add(site.text()));
        assertThat(collapsedByTheOldKeying).hasSize(1);
    }

    // ===== ROUND 4 — the published-schema half of the population =====

    @Test
    void thePublishedSchemaEnumsAreInTheDerivedPopulationAndAreClosedOverToo() {
        Map<String, List<String>> derived = reDerivedSchemaEnums();

        assertThat(derived)
                .as("the scan must actually reach the schema resources; an empty derivation would make "
                        + "the comparison below vacuously green, which is the exact shape of failure "
                        + "this widening exists to end")
                .isNotEmpty();
        assertThat(derived)
                .as("a published freshness enum changed, or a new one appeared. These are the strictest "
                        + "freshness consumers in the repo — a closed enum decides whether a response is "
                        + "valid at all — so decide what each one does with INVALID, assert it, and "
                        + "re-state the pin. Do not relax this to a subset check.")
                .containsExactlyInAnyOrderEntriesOf(PINNED_SCHEMA_ENUMS);
    }

    @Test
    void everyPublishedEnumOnASurfaceThatCanServeInvalidDeclaresIt() {
        Map<String, List<String>> derived = reDerivedSchemaEnums();

        assertThat(derived.keySet())
                .as("the surfaces with demonstrated INVALID emission must still exist")
                .containsAll(MUST_DECLARE_INVALID);
        for (String key : MUST_DECLARE_INVALID) {
            assertThat(derived.get(key))
                    .as(key + " is served INVALID on the wire (PublishedFreshnessEnumEmissionTest drives "
                            + "it; TraceBoundaryFlowSchemaTest for the trace enums), so a declaration that denies the value is a response a validating MCP "
                            + "client rejects and a contract get_tool_docs serves as a falsehood")
                    .contains(INVALID);
        }
        // ...and the converse, so the disposition of the other two is a decision rather than a gap: they
        // are GenerationFreshnessState-valued and no producer can select INVALID (see pinnedSchemaEnums).
        // If that stops being true, this cell fails and forces the emission question to be re-answered.
        derived.forEach((key, values) -> {
            if (!MUST_DECLARE_INVALID.contains(key)) {
                assertThat(values)
                        .as(key + " declares INVALID. Either a producer can now emit it — in which case "
                                + "move the key into MUST_DECLARE_INVALID with the emission evidence — or "
                                + "the declaration is wider than anything that can happen")
                        .doesNotContain(INVALID);
            }
        });
    }

    /**
     * The falsification cell for the schema half. A pin that could not report an enum missing the value
     * is the subset assertion it replaced, and the whole finding is that a subset assertion over
     * {@code traverse}'s why-not enum stayed green across a shipped violation. Exercised against the
     * exact shape that shipped: the real declaration with {@code INVALID} taken back out.
     */
    @Test
    void theSchemaDerivationReportsAnEnumThatOmitsInvalid() {
        String key = "manage_project_index.schema.json :: /outputSchema/oneOf/0/properties/freshness/enum";
        List<String> asItShipped = new ArrayList<>(reDerivedSchemaEnums().get(key));
        assertThat(asItShipped.remove(INVALID))
                .as("the value under test must actually be in the shipped declaration")
                .isTrue();

        Map<String, List<String>> regressed = new LinkedHashMap<>(reDerivedSchemaEnums());
        regressed.put(key, List.copyOf(asItShipped));

        assertThat(regressed).isNotEqualTo(PINNED_SCHEMA_ENUMS);
        assertThat(regressed.get(key)).doesNotContain(INVALID);
    }

    /**
     * ROUND 3's falsification cell for the widening itself. A wider token list that happened to derive
     * the same population would be decoration, and the claim would quietly still be narrower than it
     * reads — which is the finding, not the fix. This proves the widened scan reaches sites the
     * {@code "FRESH"}-only form structurally could not, and names three of the files it reaches.
     */
    @Test
    void theWidenedDerivationSeesSitesTheFreshOnlyScanCouldNotHave() {
        List<Site> invisibleToTheOldScan = reDerivedSites().stream()
                .filter(site -> !site.text().contains("\"FRESH\""))
                .toList();

        assertThat(invisibleToTheOldScan)
                .as("if this is empty the widening changed nothing and the completeness claim is still "
                        + "broader than the mechanism that closes it")
                .isNotEmpty();
        assertThat(invisibleToTheOldScan).extracting(Site::file)
                .as("McpRetrievalFacade's INCOMPATIBLE classifier is the site round 2 named as "
                        + "grep-invisible and then left unlisted; the other two are the CURRENT and "
                        + "FAILED families")
                .contains("McpRetrievalFacade.java", "AgentSearchReadModel.java", "JavaRetrievalCli.java");
    }

    /**
     * Feature 533 — the one consumer written FOR {@code INVALID}. {@code DegradationCauses.isDegraded} is the
     * predicate behind the producing commands' exit 3, the search tools' {@code freshness} and
     * {@code degradedCauses}, and the CLI's {@code degraded} key. {@code INVALID} is degraded, as
     * {@code PARTIAL} is; every other token, {@code FAILED} included, is not.
     */
    @Test
    void theDegradedPredicateNamesInvalidAsDegraded() {
        for (String token : AGGREGATE_TOKENS) {
            assertThat(io.effective.retrieval.core.runtime.index.DegradationCauses.isDegraded(token)).as(token)
                    .isEqualTo(INVALID.equals(token) || "PARTIAL".equals(token));
        }
        assertThat(io.effective.retrieval.core.runtime.index.DegradationCauses.isDegraded(null)).isFalse();
    }

    @Test
    void everyEnumeratedConsumerDecidesInvalidByComparisonRatherThanByABranchOfItsOwn() {
        // The bulk of the inventory compares the served token against a literal that is NOT "INVALID".
        // For those, INVALID's disposition is decided by the STRING, not by a branch anyone wrote for it:
        // the comparison is false, so the non-matching arm runs, and PINNED_INVENTORY records which arm
        // that is. Asserted as a property of the derived text so a consumer that grows an
        // `|| "INVALID".equals(...)` escape is caught and forced into a cell of its own.
        //
        // This list is the ONLY place a site is exempted, and every member of it has a cell of its own
        // below stating what it does with INVALID instead. An entry added here without such a cell is the
        // round-2 Critical being re-introduced.
        List<String> handledExplicitly = List.of(
                "case \"FRESH\", \"CURRENT\" -> GenerationFreshnessState.CURRENT;",
                "case SUCCEEDED, REUSED -> \"FRESH\";",
                "return \"FRESH\".equals(freshness) || INVALID.equals(freshness);",
                // Feature 533: theDegradedPredicateNamesInvalidAsDegraded below.
                "return \"PARTIAL\".equals(freshness) || \"INVALID\".equals(freshness);");

        for (Site site : reDerivedSites()) {
            if (handledExplicitly.contains(site.text())) {
                continue;
            }
            assertThat(site.text())
                    .as(site.file() + ":" + site.line() + " compares an aggregate token; INVALID must "
                            + "take that comparison's non-matching arm rather than gain an escape here. "
                            + "If it genuinely needs one, add the site to handledExplicitly AND a cell "
                            + "stating what it does")
                    .doesNotContain("\"" + INVALID + "\"");
        }

        // The property the guards rely on, stated once rather than assumed. Round 4: the previous form
        // here (`filter(t -> !INVALID.equals(t)).filter(INVALID::equals)`) was empty by construction for
        // ANY token list, so it could not have failed — a non-discriminating assertion inside the cell
        // whose job is discrimination. The falsifiable statement of the same property is that the token
        // list carries INVALID exactly once and spells nothing else the same way.
        assertThat(AGGREGATE_TOKENS).containsOnlyOnce(INVALID).doesNotHaveDuplicates();
    }

    /**
     * ROUND 3 — the disposition of the two {@code "CURRENT"} sites the {@code "FRESH"}-only scan could
     * not see, asserted BEHAVIOURALLY rather than argued from the source.
     *
     * <p>{@code AgentSearchReadModel} compares {@code callbacks.freshness()} — the RAW in-memory field,
     * which speaks a different vocabulary ({@code CURRENT}/{@code STALE}/{@code NOT_INDEXED}) from the
     * aggregate. If it had been the aggregate, an {@code INVALID} generation would have taken the
     * not-CURRENT arm and {@code search_artifacts} would answer {@code retrieval.stale_generation}:
     * "Lucene and graph generations differ" about a generation whose generations agree.
     */
    @Test
    void searchArtifactsNeverCallsAnInvalidGenerationStale(@TempDir Path project) {
        RetrievalService service = CoverageServiceFixture.serviceWith(project,
                io.effective.retrieval.core.runtime.index.CoverageCensus.CENSUS_SCHEMA_VERSION,
                CoverageServiceFixture.demotingCensus(), CoverageServiceFixture.healthyKinds(),
                CoverageServiceFixture.healthyLinkTypes());

        assertThat(service.status().freshness()).isEqualTo(INVALID);
        assertThat(service.searchArtifactsForAgent("Head", null, null,
                        io.effective.retrieval.core.api.model.RetrievalControls.defaults()).diagnostics())
                .doesNotContain("retrieval.stale_generation");
    }

    /**
     * ROUND 3 — the five {@code "FAILED".equalsIgnoreCase(status.freshness())} exit-code decisions, also
     * invisible to the {@code "FRESH"}-only scan.
     *
     * <p>An {@code INVALID} generation is not {@code FAILED}, so {@code er status} and both snapshot tools
     * report {@code ok} for it. That is FR-032's publish-never-refuse rule applied to the operational surface,
     * and it is RECORDED here rather than left implicit.
     *
     * <p>Feature 533 revisited the consequence this cell named, that a CI gate keyed on the exit code sees a
     * demoted index as a success, and decided it the other way for the producing commands: {@code er index},
     * {@code reindex} and {@code snapshot import} still publish the generation, but exit 3 for a
     * {@code PARTIAL} or {@code INVALID} one unless {@code --degraded-ok} is passed.
     */
    @Test
    void theOperationalOkFlagsTreatInvalidAsPublishedNotFailed() {
        // Round 4: this cell used to open with assertThat("FAILED".equalsIgnoreCase(INVALID)).isFalse(),
        // a fact about two string literals that no change to the tree could ever falsify. The disposition
        // is about REAL SITES, so it is derived from them: seven ok/exit decisions compare the served
        // token against "FAILED" case-insensitively, and none of them has grown an INVALID arm.
        List<Site> okFlagSites = reDerivedSites().stream()
                .filter(site -> site.text().contains("\"FAILED\".equalsIgnoreCase("))
                .toList();
        assertThat(okFlagSites)
                .as("the two snapshot tools, the CLI's shared producing-command exit rule (feature 533's "
                        + "exitFor) and its two status decisions; zero here would make the disposition below a "
                        + "statement about nothing")
                .hasSize(5);
        assertThat(okFlagSites).allSatisfy(site -> assertThat(site.text())
                .as(site.file() + ":" + site.line() + " — FR-032: INVALID is published with a label, "
                        + "never reported as a failed run, so no ok/exit decision may branch on it")
                .doesNotContain(INVALID));

        assertThat(CoverageVerdictEvaluator.loadedSuccessfully("FAILED")).isFalse();
        assertThat(CoverageVerdictEvaluator.loadedSuccessfully(INVALID)).isTrue();

        // Feature 533 (FR-001, clarified 2026-12-03) supersedes this disposition for the CLI's PRODUCING
        // commands only: index, reindex and snapshot import still publish an INVALID generation, but exit 3
        // (degraded) unless --degraded-ok accepts it, and ok is exit == 0. The FAILED arm above is unchanged;
        // the degraded arm is this predicate. The exit codes themselves are asserted per state in
        // DegradedExitTest (retrieval-tests), which can drive the CLI; `status` and both snapshot tools keep
        // the FAILED-only rule.
        assertThat(io.effective.retrieval.core.runtime.index.DegradationCauses.isDegraded(INVALID)).isTrue();
        assertThat(io.effective.retrieval.core.runtime.index.DegradationCauses.isDegraded("FAILED")).isFalse();
    }

    // ===== the sites handled EXPLICITLY, asserted one by one =====

    @Test
    void theOneValueMappingSwitchHandlesInvalidExplicitly() {
        // RetrievalService.impactFreshness — overlaps ImpactFreshnessMappingTest deliberately: that file
        // asserts the TABLE is right, this one asserts the INVENTORY is closed and that this row is the
        // reason the switch is not merely fail-closed.
        assertThat(map(INVALID)).isEqualTo(GenerationFreshnessState.INVALID);
        assertThat(map("A_TOKEN_THIS_BUILD_DOES_NOT_KNOW"))
                .isEqualTo(GenerationFreshnessState.NOT_INDEXED);
    }

    /**
     * The one predicate a "not FRESH" guard would have been WRONG to fail closed on. Its failure arms
     * map to {@code INCOMPATIBLE} ("the on-disk index cannot be read") and to {@code NOT_INDEXED} ("index
     * this project before switching to it"); both are false statements about a generation that opened
     * and bound.
     */
    @Test
    void theSharedLoadGateAdmitsInvalidBecauseAnInvalidGenerationIsReadable() {
        assertThat(CoverageVerdictEvaluator.loadedSuccessfully("FRESH")).isTrue();
        assertThat(CoverageVerdictEvaluator.loadedSuccessfully(INVALID)).isTrue();

        // ...and nothing else is admitted. An unreadable generation is still refused.
        assertThat(CoverageVerdictEvaluator.loadedSuccessfully("INCOMPATIBLE")).isFalse();
        assertThat(CoverageVerdictEvaluator.loadedSuccessfully("NOT_INDEXED")).isFalse();
        assertThat(CoverageVerdictEvaluator.loadedSuccessfully("FAILED")).isFalse();
        assertThat(CoverageVerdictEvaluator.loadedSuccessfully("STALE")).isFalse();
        assertThat(CoverageVerdictEvaluator.loadedSuccessfully("PARTIAL")).isFalse();
        assertThat(CoverageVerdictEvaluator.loadedSuccessfully(null)).isFalse();
    }

    /**
     * The structural half of the C1 fix: the load/bind gates must ROUTE THROUGH the shared predicate
     * rather than each restating it. The regression was a restated predicate widened at two of its call
     * sites and missed at the others; a private copy is how that happens, so no private copy is allowed
     * to exist. This cell is deliberately source-text-based — the gates are private, behind async job
     * and per-root binding wiring — and it is the pin the text-scan above cannot provide, because a call
     * to a shared helper carries no {@code "FRESH"} literal for the scan to find.
     */
    @Test
    void noLoadOrBindGateKeepsAPrivateFreshOnlyCopyOfTheSharedPredicate() {
        String mcp = read(sourceOf("retrieval-mcp", "io/effective/retrieval/mcp/McpRetrievalFacade.java"));
        String cli = read(sourceOf("retrieval-cli",
                "io/effective/retrieval/cli/RetrievalCliFacade.java"));

        // The exact predicate the regression wore, in both facades. `loaded` is the local name every
        // loadStoredIndex result carries.
        assertThat(mcp).doesNotContain("if (!\"FRESH\".equals(loaded.freshness()))");
        assertThat(cli).doesNotContain("if (!\"FRESH\".equals(loaded.freshness()))");

        // Every gate that consumes a loadStoredIndex result routes through the shared predicate: the MCP
        // facade via its one delegating helper, the CLI facade by calling it directly.
        assertThat(mcp).contains("CoverageVerdictEvaluator.loadedSuccessfully(loaded.freshness())");
        assertThat(mcp.split("if \\(!loadedSuccessfully\\(loaded\\)\\)", -1).length - 1)
                .as("indexProject, indexStatus(Path), switchProject, ensureAutoBound and the STALE_LOCK "
                        + "backstop all gate on the shared predicate")
                .isEqualTo(5);
        assertThat(cli).contains("CoverageVerdictEvaluator.loadedSuccessfully(loaded.freshness())");
    }

    /**
     * ROUND 2 — the cell the round-1 shape could not have been. Counting occurrences of the shared
     * predicate cannot see a gate that never calls it: {@code ensureAutoBound} kept
     * {@code if ("FRESH".equals(loaded.freshness()))}, the count of shared-predicate calls was still
     * exactly what the pin said, and the text inventory above listed that line as an ACCEPTED exemption.
     * Two green completeness claims over a live regression that made every {@code INVALID} generation
     * unreachable on the only bind route the default MCP tool tier exposes.
     *
     * <p>So this cell keys on the BINDING EFFECT rather than on any predicate text: wherever a facade
     * assigns a {@code loadStoredIndex} result to a local and then, in the following lines, mutates
     * {@code activeService} / {@code activeProjectRoot} / {@code activeReadRoot} (directly or through
     * the CLI's ownership-transfer helper {@code publishActive}), the shared predicate
     * must appear between the two. That is falsifiable against a gate written with a predicate nobody
     * thought to grep for — {@code freshness().startsWith("FRE")}, an enum compare, a new private helper
     * — which is precisely the failure mode that survived a full review round.
     *
     * <p>It is deliberately NOT "every {@code loadStoredIndex} result must be gated". Most of the calls
     * in both facades discard their result: they exist to open the snapshot before a read
     * ({@code getArchitecture}, {@code getTestCoverage}, the packet builders), and gating them would be
     * meaningless. Two more assign a result and decide something OTHER than a binding —
     * {@code indexStatus(Path)}, which is documented side-effect-free with respect to binding, and
     * {@code diagnoseUnbound}, which classifies a candidate that already failed to bind. Requiring the
     * bind predicate of those would be a false rule, and a false rule gets relaxed rather than obeyed.
     */
    @Test
    void everyBindThatFollowsAStoredIndexLoadRoutesThroughTheSharedPredicate() {
        Map<String, String> facades = new LinkedHashMap<>();
        facades.put("McpRetrievalFacade.java",
                read(sourceOf("retrieval-mcp", "io/effective/retrieval/mcp/McpRetrievalFacade.java")));
        facades.put("RetrievalCliFacade.java",
                read(sourceOf("retrieval-cli", "io/effective/retrieval/cli/RetrievalCliFacade.java")));

        List<String> ungatedBinds = new ArrayList<>();
        int bindingWindows = 0;
        for (Map.Entry<String, String> facade : facades.entrySet()) {
            List<String> lines = facade.getValue().lines().toList();
            for (int i = 0; i < lines.size(); i++) {
                String trimmed = lines.get(i).trim();
                boolean assignedLoad = trimmed.contains(".loadStoredIndex(") && trimmed.contains("=")
                        && !trimmed.startsWith("*") && !trimmed.startsWith("//");
                if (!assignedLoad) {
                    continue;
                }
                String window = String.join("\n", lines.subList(i, Math.min(i + 10, lines.size())));
                boolean binds = window.contains("activeService =") || window.contains("activeProjectRoot =")
                        || window.contains("activeReadRoot =") || window.contains("publishActive(");
                if (!binds) {
                    continue; // load-and-classify, not load-and-bind; see the javadoc.
                }
                bindingWindows++;
                if (!window.contains("loadedSuccessfully(")) {
                    ungatedBinds.add(facade.getKey() + ":" + (i + 1) + "  " + trimmed);
                }
            }
        }

        assertThat(bindingWindows)
                .as("the scan must actually find the load-then-bind windows — MCP switchProject, MCP "
                        + "ensureAutoBound and CLI switchProject at minimum. Zero would make the "
                        + "assertion below vacuously green, which is the exact shape of failure this "
                        + "cell exists to end")
                .isGreaterThanOrEqualTo(3);
        assertThat(ungatedBinds)
                .as("a bind decided by anything other than CoverageVerdictEvaluator.loadedSuccessfully: "
                        + "an INVALID generation is READABLE, so a private gate here silently makes it "
                        + "unbindable and every read surface then reports not-indexed about an indexed "
                        + "project")
                .isEmpty();
    }

    @Test
    void theEnumValuedBranchStaysFailQuietForInvalid() {
        // StructuralSearchService.addFreshnessDiagnostic adds a diagnostic for NOT_INDEXED and for STALE
        // and nothing otherwise. FAIL-QUIET is the recorded decision for INVALID there: the surface still
        // degrades through its own freshness field, and inventing a structural-search diagnostic for a
        // coverage verdict would duplicate a code this feature pins to one producer.
        String source = read(sourceOf("retrieval-core-runtime",
                "io/effective/retrieval/core/runtime/structural/StructuralSearchService.java"));
        String body = source.substring(source.indexOf("addFreshnessDiagnostic(List<String> diagnostics"));
        body = body.substring(0, body.indexOf("\n    }"));

        // Exactly two values are branched on, and INVALID is neither.
        assertThat(body).contains("GenerationFreshnessState.NOT_INDEXED");
        assertThat(body).contains("GenerationFreshnessState.STALE");
        assertThat(body).doesNotContain("INVALID");
        assertThat(GenerationFreshnessState.INVALID)
                .isNotEqualTo(GenerationFreshnessState.NOT_INDEXED)
                .isNotEqualTo(GenerationFreshnessState.STALE);
    }

    @Test
    void theTraverseAdmissionGuardRecognisesEveryInvalidDemoterNotJustTheCoverageError() {
        // TraverseReadModel's early return. Post-T039 its condition carries `!invalidDemoted`, keyed on
        // the DEMOTER set — which admits index.census_missing, the code deliberately kept OUT of 337's
        // absence-unreliable set. A guard keyed on the 337 set would pass every coverage-violation cell
        // and leave the FR-037 shape publishing retrieval.stale_generation for a generation that is not
        // stale: F1 surviving its own fix on a second code.
        String source = read(sourceOf("retrieval-core-runtime",
                "io/effective/retrieval/core/runtime/service/TraverseReadModel.java"));

        assertThat(source).contains("StructuralPlausibilityRegistry.demotesToInvalid(s.diagnostics())");
        assertThat(source).contains("&& !invalidDemoted");
    }

    /**
     * The final review's I2: {@code trace_path} and {@code describe_artifact_structure} carried the SAME
     * F1 defect {@code TraverseReadModel} fixed — an early return / WARN asserting
     * {@code retrieval.stale_generation} ("Lucene and graph generations differ") about a generation that
     * is current and merely incomplete. Both are now keyed on the same demoter set.
     */
    @Test
    void theOtherTwoStaleGenerationClaimsAreKeyedOnTheDemoterSetToo() {
        String source = read(sourceOf("retrieval-core-runtime",
                "io/effective/retrieval/core/runtime/service/RetrievalService.java"));

        // trace_path: the early return now admits a demoted generation.
        assertThat(source).contains(
                "if (!\"FRESH\".equals(status.freshness()) && !driftDetectedOnLoad && !invalidDemoted) {");
        assertThat(source).contains(
                "boolean invalidDemoted = StructuralPlausibilityRegistry.demotesToInvalid("
                        + "status.diagnostics());");
        // describe_artifact_structure: the "Lucene and graph generations differ." WARN is suppressed for
        // a generation whose only non-FRESH-ness is the coverage demotion.
        assertThat(source).contains("&& !StructuralPlausibilityRegistry.demotesToInvalid("
                + "currentStatus.diagnostics())) {");
    }

    @Test
    void theEnumRoundTripsThroughThePersistedGenerationManifest() {
        // PersistedGenerationManifestService calls GenerationFreshnessState.valueOf(...) on a value it
        // wrote itself. A new member that could not be read back would throw on the next load of a
        // manifest this build produced.
        assertThat(GenerationFreshnessState.valueOf(INVALID)).isEqualTo(GenerationFreshnessState.INVALID);
        assertThat(GenerationFreshnessState.INVALID.name()).isEqualTo(INVALID);
        assertThat(GenerationFreshnessState.values()).contains(GenerationFreshnessState.INVALID);
    }

    // ===== helpers =====

    private static GenerationFreshnessState map(String freshness) {
        return new RetrievalService()
                .impactFreshness(new RetrievalStatus("gen-1", "gen-1", freshness, List.of()));
    }

    /**
     * The pin-versus-derivation comparison, as a MULTISET per file so identical sites cannot collapse.
     * Extracted so {@link #theReDerivationSeesTwoIdenticalSitesAsTwo()} can falsify it directly.
     *
     * @return one human-readable line per disagreement; empty when the pin and the tree agree exactly
     */
    private static List<String> mismatches(Map<String, List<String>> pinned,
            Map<String, List<String>> derived) {
        List<String> problems = new ArrayList<>();
        Set<String> files = new LinkedHashSet<>(derived.keySet());
        files.addAll(pinned.keySet());
        for (String file : files) {
            List<String> pinnedTexts = new ArrayList<>(pinned.getOrDefault(file, List.of()));
            for (String text : derived.getOrDefault(file, List.of())) {
                // remove() is the multiset step: the SECOND identical occurrence finds nothing left to
                // consume and is reported, which is precisely what the set-keyed shape could not do.
                if (!pinnedTexts.remove(text)) {
                    problems.add("UNLISTED  " + file + " :: " + text);
                }
            }
            pinnedTexts.forEach(text -> problems.add("PINNED-BUT-GONE  " + file + " :: " + text));
        }
        return problems;
    }

    private static Map<String, List<String>> byFile(List<Site> sites) {
        Map<String, List<String>> derived = new LinkedHashMap<>();
        for (Site site : sites) {
            derived.computeIfAbsent(site.file(), k -> new ArrayList<>()).add(site.text());
        }
        return derived;
    }

    private static String render(List<Site> sites) {
        StringBuilder out = new StringBuilder();
        sites.forEach(site -> out.append("  ").append(site.file()).append(':').append(site.line())
                .append("  ").append(site.text()).append(System.lineSeparator()));
        return out.toString();
    }

    /**
     * The enumerating scan, re-run: every comparison against ANY aggregate token in production sources.
     *
     * <p>Widened in round 3 from {@code "FRESH"}-only. The narrow form could not observe half the
     * population it was published as covering — see {@link #AGGREGATE_TOKENS}.
     */
    private static List<Site> reDerivedSites() {
        List<Site> sites = new ArrayList<>();
        for (String module : MODULES) {
            Path base = moduleRoot(module).resolve("src/main/java");
            if (!Files.isDirectory(base)) {
                throw new IllegalStateException("module source root not found: " + base.toAbsolutePath());
            }
            try (Stream<Path> tree = Files.walk(base)) {
                for (Path file : tree.filter(p -> p.toString().endsWith(".java")).sorted().toList()) {
                    int lineNumber = 0;
                    for (String line : read(file).lines().toList()) {
                        lineNumber++;
                        String trimmed = line.trim();
                        if (trimmed.startsWith("*") || trimmed.startsWith("//")) {
                            continue;
                        }
                        if (AGGREGATE_TOKENS.stream().noneMatch(t -> trimmed.contains("\"" + t + "\""))) {
                            continue;
                        }
                        if (!trimmed.contains("equals") && !trimmed.contains("case ")) {
                            continue; // a producer that merely writes the literal, not a consumer
                        }
                        sites.add(new Site(file.getFileName().toString(), lineNumber, trimmed));
                    }
                }
            } catch (IOException ex) {
                throw new UncheckedIOException(ex);
            }
        }
        return List.copyOf(sites);
    }

    /**
     * ROUND 4 — the same enumerating scan over the published tool schemas, which live in
     * {@code src/main/resources} and were therefore outside the derived population entirely.
     *
     * @return {@code file :: json-pointer} → the declared token list, verbatim and in declaration order,
     *         for every closed {@code enum} anywhere in a tool schema that names at least one aggregate
     *         freshness token. JSON {@code null} (a legal member of {@code manage_snapshot}'s enum) is
     *         carried as the string {@code "null"} so the pin can state it.
     */
    private static Map<String, List<String>> reDerivedSchemaEnums() {
        Path base = moduleRoot("retrieval-mcp").resolve("src/main/resources/mcp/tools");
        if (!Files.isDirectory(base)) {
            throw new IllegalStateException("tool-schema root not found: " + base.toAbsolutePath());
        }
        Map<String, List<String>> derived = new LinkedHashMap<>();
        try (Stream<Path> tree = Files.list(base)) {
            for (Path file : tree.filter(p -> p.toString().endsWith(".schema.json")).sorted().toList()) {
                collectFreshnessEnums(new ObjectMapper().readTree(read(file)), "",
                        file.getFileName().toString(), derived);
            }
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        return Map.copyOf(derived);
    }

    private static void collectFreshnessEnums(JsonNode node, String pointer, String file,
            Map<String, List<String>> out) {
        if (node.isObject()) {
            node.properties().forEach(entry -> {
                String childPointer = pointer + "/" + entry.getKey();
                if ("enum".equals(entry.getKey()) && entry.getValue().isArray()) {
                    List<String> values = new ArrayList<>();
                    entry.getValue().forEach(v -> values.add(v.isNull() ? "null" : v.asText()));
                    if (values.stream().anyMatch(AGGREGATE_TOKENS::contains)) {
                        out.put(file + " :: " + childPointer, List.copyOf(values));
                    }
                }
                collectFreshnessEnums(entry.getValue(), childPointer, file, out);
            });
        } else if (node.isArray()) {
            for (int i = 0; i < node.size(); i++) {
                collectFreshnessEnums(node.get(i), pointer + "/" + i, file, out);
            }
        }
    }

    private static Path sourceOf(String module, String relative) {
        return moduleRoot(module).resolve("src/main/java").resolve(relative);
    }

    /** Surefire runs with the MODULE directory as cwd; the sibling form covers a test-jar consumer. */
    private static Path moduleRoot(String module) {
        Path direct = Path.of(module);
        return Files.isDirectory(direct) ? direct : Path.of("..", module);
    }

    private static String read(Path path) {
        try {
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }
}
