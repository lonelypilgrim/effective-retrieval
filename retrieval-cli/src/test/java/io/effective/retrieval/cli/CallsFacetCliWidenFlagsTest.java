package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.commands.ImpactCommand;
import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 343, SC-007 leg 4 — {@code --include-mentions} and {@code --include-may} on BOTH CLI commands.
 *
 * <p>Leg 4 is two commands, not one. SC-007 was tightened on 2026-08-15 because the earlier wording named
 * both MCP tools but only one CLI surface: a search-only or impact-only wire would have passed the
 * criterion while failing the constitution's MCP/CLI parity requirement. {@code er impact} and
 * {@code er search} have SEPARATE parsers, so each needs its own cell.
 *
 * <p>Both flags are VALUELESS booleans. The trap the CLI records for {@code --appendix-placement} and
 * {@code --tie-break} is the opposite one — a value-TAKING option listed in {@code VALUELESS_FLAGS} has its
 * value silently swallowed as a positional. These two take no value, so the set is correct for them, and
 * the cells below prove the flag actually reaches the controls rather than being consumed as a positional.
 */
class CallsFacetCliWidenFlagsTest {

    @TempDir
    Path projectRoot;

    private static final String GEN = "gen-343-cli";

    // ---- er impact ------------------------------------------------------------------------------

    @Test
    @DisplayName("er impact --include-mentions / --include-may reach RetrievalControls")
    void impactCliFlagsReachTheControls() {
        CapturingService service = new CapturingService();

        CliTestFixture.Invocation inv = CliTestFixture.run(new RetrievalCliFacade(service),
                "impact", "java.method:x", "--include-mentions", "--include-may");

        assertThat(inv.exitCode()).isZero();
        assertThat(service.lastQuery.controls().includeMentions()).isTrue();
        assertThat(service.lastQuery.controls().includeMay()).isTrue();
    }

    @Test
    @DisplayName("er impact defaults BOTH widens to false — the filters are the default")
    void impactCliDefaultsBothToFalse() {
        CapturingService service = new CapturingService();

        CliTestFixture.run(new RetrievalCliFacade(service), "impact", "java.method:x");

        assertThat(service.lastQuery.controls().includeMentions()).isFalse();
        assertThat(service.lastQuery.controls().includeMay()).isFalse();
    }

    @Test
    @DisplayName("er impact: the two flags are independent")
    void impactCliFlagsAreIndependent() {
        CapturingService mentionsOnly = new CapturingService();
        CliTestFixture.run(new RetrievalCliFacade(mentionsOnly), "impact", "java.method:x",
                "--include-mentions");
        assertThat(mentionsOnly.lastQuery.controls().includeMentions()).isTrue();
        assertThat(mentionsOnly.lastQuery.controls().includeMay()).isFalse();

        CapturingService mayOnly = new CapturingService();
        CliTestFixture.run(new RetrievalCliFacade(mayOnly), "impact", "java.method:x", "--include-may");
        assertThat(mayOnly.lastQuery.controls().includeMentions()).isFalse();
        assertThat(mayOnly.lastQuery.controls().includeMay()).isTrue();
    }

    @Test
    @DisplayName("VALUELESS_FLAGS: a flag before the artifact id does not swallow it as a value")
    void valuelessFlagDoesNotConsumeTheFollowingArgument() {
        // The concrete symptom the VALUELESS_FLAGS registration prevents: if these were treated as
        // value-taking, `--include-may java.method:x` would consume the id and the command would report a
        // missing argument (or analyse the wrong artifact) rather than setting the flag.
        CapturingService service = new CapturingService();

        CliTestFixture.Invocation inv = CliTestFixture.run(new RetrievalCliFacade(service),
                "impact", "java.method:x", "--include-may", "--max-depth", "3");

        assertThat(inv.exitCode()).isZero();
        assertThat(service.lastQuery.artifactId()).isEqualTo("java.method:x");
        assertThat(service.lastQuery.controls().includeMay()).isTrue();
        assertThat(service.lastQuery.controls().maxDepth())
                .as("the value-taking option AFTER the valueless flag still parses")
                .isEqualTo(3);
    }

    // ---- ImpactCommand back-compat (the arity pin T038 requires) ---------------------------------

    @Test
    @DisplayName("ImpactCommand's back-compat constructors still compile and default both widens to false")
    void impactCommandBackCompatConstructorsDefaultBothToFalse() {
        // The 7-arg form (pre-287) and the 8-arg form (pre-343) are the shapes existing call sites use.
        ImpactCommand sevenArg = new ImpactCommand("java.method:x", null, null, 8, 0.25, 20, 32768);
        ImpactCommand eightArg = new ImpactCommand("java.method:x", null, null, 8, 0.25, 20, 32768, true);

        assertThat(sevenArg.includeMentions()).isFalse();
        assertThat(sevenArg.includeMay()).isFalse();
        assertThat(eightArg.includeLexical()).isTrue();
        assertThat(eightArg.includeMentions()).isFalse();
        assertThat(eightArg.includeMay()).isFalse();
        // ...and toQuery() threads them, so the record components are not merely stored.
        assertThat(new ImpactCommand("java.method:x", null, null, 8, 0.25, 20, 32768, false, true, true)
                .toQuery().controls().includeMentions()).isTrue();
        assertThat(new ImpactCommand("java.method:x", null, null, 8, 0.25, 20, 32768, false, true, true)
                .toQuery().controls().includeMay()).isTrue();
    }

    // ---- er search ------------------------------------------------------------------------------

    @Test
    @DisplayName("er search --include-mentions / --include-may reach RetrievalControls")
    void searchCliFlagsReachTheControls() {
        // The final review's Critical: the two cells below assert only exit code / stderr / stdout, so
        // DELETING `.withIncludeMentions(...)/.withIncludeMay(...)` from JavaRetrievalCli's search wither
        // chain left both green — the flags stay registered in VALUELESS_FLAGS and still PARSE, they just
        // stop meaning anything. `er impact` was always asserted on controls(); `er search` was not, and
        // leg 4 is TWO commands. Asserted here on the same RetrievalControls the service receives.
        CapturingSearchService service = new CapturingSearchService();

        CliTestFixture.Invocation inv = CliTestFixture.run(new RetrievalCliFacade(service),
                "search", "OrderService", "--include-mentions", "--include-may", "--format", "json");

        assertThat(inv.exitCode()).isZero();
        assertThat(service.lastControls).as("the command must reach the service at all").isNotNull();
        assertThat(service.lastControls.includeMentions()).isTrue();
        assertThat(service.lastControls.includeMay()).isTrue();
    }

    @Test
    @DisplayName("er search defaults BOTH widens to false — the filters are the default")
    void searchCliDefaultsBothToFalse() {
        CapturingSearchService service = new CapturingSearchService();

        CliTestFixture.run(new RetrievalCliFacade(service), "search", "OrderService", "--format", "json");

        assertThat(service.lastControls).isNotNull();
        assertThat(service.lastControls.includeMentions()).isFalse();
        assertThat(service.lastControls.includeMay()).isFalse();
    }

    @Test
    @DisplayName("er search: the two flags are independent")
    void searchCliFlagsAreIndependent() {
        CapturingSearchService mentionsOnly = new CapturingSearchService();
        CliTestFixture.run(new RetrievalCliFacade(mentionsOnly), "search", "OrderService",
                "--include-mentions", "--format", "json");
        assertThat(mentionsOnly.lastControls.includeMentions()).isTrue();
        assertThat(mentionsOnly.lastControls.includeMay()).isFalse();

        CapturingSearchService mayOnly = new CapturingSearchService();
        CliTestFixture.run(new RetrievalCliFacade(mayOnly), "search", "OrderService",
                "--include-may", "--format", "json");
        assertThat(mayOnly.lastControls.includeMentions()).isFalse();
        assertThat(mayOnly.lastControls.includeMay()).isTrue();
    }

    @Test
    @DisplayName("er search --include-mentions / --include-may parse and are accepted")
    void searchCliAcceptsBothFlags() {
        // PG-2 finding recorded here: `SearchCommand` builds RetrievalControls through the back-compat
        // constructors, which default both components to false, and the CLI's own wither chain is the ONLY
        // place the search command expresses them — so no SearchCommand component was added. If someone
        // later adds one and forgets to thread it, this exit code turns non-zero.
        CliTestFixture.Invocation both = CliTestFixture.run(new RetrievalCliFacade(searchService()),
                "search", "OrderService", "--include-mentions", "--include-may", "--format", "json");

        assertThat(both.exitCode()).isZero();
        assertThat(both.stderr()).doesNotContain("Unknown");
    }

    @Test
    @DisplayName("er search: each flag parses on its own, and the query is not swallowed")
    void searchCliFlagsDoNotConsumeTheQuery() {
        for (String flag : List.of("--include-mentions", "--include-may")) {
            CliTestFixture.Invocation inv = CliTestFixture.run(new RetrievalCliFacade(searchService()),
                    "search", "OrderService", flag, "--format", "json");

            assertThat(inv.exitCode()).as("%s must parse as a valueless flag", flag).isZero();
            assertThat(inv.stdout()).as("%s must not swallow the query", flag).isNotEmpty();
        }
    }

    @Test
    @DisplayName("the search usage line documents both widens as opt-in, not as negations")
    void searchUsageLineDocumentsBothFlags() {
        // The controls ARE the operator-facing affordance for "show me what the default dropped". Omitting
        // the required query argument prints the usage line on stderr.
        CliTestFixture.Invocation inv = CliTestFixture.run(
                new RetrievalCliFacade(new RetrievalService()), "search");

        assertThat(inv.stderr()).contains("--include-mentions");
        assertThat(inv.stderr()).contains("--include-may");
    }

    // ---- fixtures --------------------------------------------------------------------------------

    /** Captures the ImpactQuery the CLI builds, so leg 4 is asserted on the CONTROLS, not on rendering. */
    private static final class CapturingService extends RetrievalService {
        private ImpactQuery lastQuery;

        @Override
        public ImpactResult impact(ImpactQuery query) {
            lastQuery = query;
            return new ImpactResult("java.method:x", List.of(), GenerationFreshnessState.CURRENT, null,
                    List.of());
        }
    }

    private RetrievalService searchService() {
        return new RetrievalService(null, indexedLucene(), new GraphTraversalService(),
                new GraphSnapshotStore(), new IndexingManifestStore(), projectRoot);
    }

    private static LuceneArtifactSearch indexedLucene() {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.index(List.of(artifact("java.class:OrderService", "OrderService")), GEN);
        return lucene;
    }

    /**
     * Captures the RetrievalControls {@code er search} builds. The command's no-cursor / no-invalid-arg path
     * calls the facade's 4-arg overload, and every {@code searchArtifactsForAgent} overload in
     * {@code RetrievalService} funnels into this 8-arg one — so overriding it alone catches whichever
     * dispatch shape the command takes. It is a REAL indexed service (super-delegating), so exit code and
     * rendering stay exactly what the parse-only cells below assert.
     */
    private final class CapturingSearchService extends RetrievalService {
        private RetrievalControls lastControls;

        private CapturingSearchService() {
            super(null, indexedLucene(), new GraphTraversalService(), new GraphSnapshotStore(),
                    new IndexingManifestStore(), projectRoot);
        }

        @Override
        public AgentNavigationResponse<RankedResult> searchArtifactsForAgent(String query, String kindFilter,
                String moduleFilter, RetrievalControls controls, String cursor, boolean invalidTestScope,
                boolean invalidMinConfidence, boolean invalidPhase) {
            lastControls = controls;
            return super.searchArtifactsForAgent(query, kindFilter, moduleFilter, controls, cursor,
                    invalidTestScope, invalidMinConfidence, invalidPhase);
        }
    }

    private static Artifact artifact(String id, String name) {
        Evidence evidence = new Evidence("test", "src/" + name + ".java", 1, 1, name, "fixture",
                Confidence.EXACT);
        return new Artifact(id, "java.class", "orders", name, "com.example." + name, "summary " + name,
                name + " fixture text", "src/" + name + ".java:L1", Map.of(), "test", GEN,
                List.of(evidence));
    }

    /** Referenced so the record default and the CLI default are visibly the same literal. */
    @Test
    @DisplayName("the CLI default agrees with the record default (no graphExpand-shaped split)")
    void cliDefaultAgreesWithTheRecordDefault() {
        assertThat(RetrievalControls.defaults().includeMentions()).isFalse();
        assertThat(RetrievalControls.defaults().includeMay()).isFalse();
        assertThat(new ImpactCommand("java.method:x", null, null, 8, 0.25, 20, 32768)
                .toQuery().controls().includeMentions()).isFalse();
        assertThat(new ImpactCommand("java.method:x", null, null, 8, 0.25, 20, 32768)
                .toQuery().controls().includeMay()).isFalse();
    }
}
