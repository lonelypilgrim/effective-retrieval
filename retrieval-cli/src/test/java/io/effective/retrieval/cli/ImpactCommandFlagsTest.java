package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.commands.ImpactCommand;
import io.effective.retrieval.core.api.model.DiffSeedRequest;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.ImpactOrigin;
import io.effective.retrieval.core.api.model.ImpactOrigins;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.ImpactResult;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 531 (FR-018, D9): the {@code er impact} flags for the new origin modes, read off the exact
 * {@link ImpactQuery} the CLI hands its facade. Parse errors are usage errors (exit 2) that never reach the facade;
 * mode conflicts are NOT parse errors — they reach the read model as {@code modeConflict} so it can refuse them
 * with a coded diagnostic.
 */
class ImpactCommandFlagsTest {

    private static final String A = "java.method:com.acme.A#a()";
    private static final String B = "java.method:com.acme.B#b()";
    private static final String NL = System.lineSeparator();

    @Test
    void idsSplitsOnCommasTrimsEachEntryAndKeepsEmptyEntriesForTheReadModelToRefuse() {
        ImpactQuery trimmed = onlyQuery("impact", "--ids", " " + A + " , " + B + " ");
        ImpactQuery holes = onlyQuery("impact", "--ids", A + ",," + B + ",");

        assertThat(trimmed.artifactIds()).containsExactly(A, B);
        assertThat(trimmed.artifactId()).isNull();
        assertThat(trimmed.diffSeeds()).isNull();
        assertThat(trimmed.modeConflict()).isFalse();
        assertThat(holes.artifactIds()).containsExactly(A, "", B, "");
        assertThat(holes.modeConflict()).isFalse();
    }

    @Test
    void preserveRawMultiTokensForStrictDecodingWhileSingleTokensStillTrim() {
        String oversized = " ".repeat(128) + "Mg==";
        assertThat(onlyQuery("impact", "--ids", A + "," + B, "--cursor", oversized).cursor()).isEqualTo(oversized);
        assertThat(onlyQuery("impact", "--from-diff", "--cursor", oversized).cursor()).isEqualTo(oversized);
        assertThat(onlyQuery("impact", A, "--cursor", oversized).cursor()).isEqualTo("Mg==");
    }

    @Test
    void idsModeKeepsEveryControlAndTheCursor() {
        ImpactQuery query = onlyQuery("impact", "--ids", A + "," + B, "--max-results", "3", "--max-depth", "2",
                "--max-response-size", "4096", "--include-may", "--include-import-only", "--link-types",
                "calls, declares", "--cursor", "bzE=");

        assertThat(query.artifactIds()).containsExactly(A, B);
        assertThat(query.cursor()).isEqualTo("bzE=");
        assertThat(query.controls().maxResults()).isEqualTo(3);
        assertThat(query.controls().maxDepth()).isEqualTo(2);
        assertThat(query.controls().maxResponseSize()).isEqualTo(4096);
        assertThat(query.controls().includeMay()).isTrue();
        assertThat(query.controls().includeImportOnly()).isTrue();
        assertThat(query.controls().includeMentions()).isFalse();
        assertThat(query.controls().allowedLinkTypes()).isEqualTo(Set.of("calls", "declares"));
    }

    @Test
    void fromDiffCarriesBaseHeadAndEveryRepeatedDiffPathInCommandLineOrder() {
        ImpactQuery query = onlyQuery("impact", "--diff-path", "src/main", "--from-diff", "--base", "main",
                "--head", "topic", "--diff-path", "docs");

        assertThat(query.diffSeeds()).isEqualTo(new DiffSeedRequest("main", "topic", List.of("src/main", "docs")));
        assertThat(query.modeConflict()).isFalse();
        assertThat(query.artifactId()).isNull();
        assertThat(query.artifactIds()).isNull();
    }

    @Test
    void eachDiffPathIsOneVerbatimPathSoACommaOrEdgeSpaceInsideItIsKeptAsMcpKeepsIt() {
        ImpactQuery query = onlyQuery("impact", "--from-diff", "--diff-path", "docs/a,b.md", "--diff-path", " etc ");

        assertThat(query.diffSeeds().diffPaths()).containsExactly("docs/a,b.md", " etc ");
    }

    @Test
    void anEmptyDiffPathIsKeptSoTheReadModelRefusesItRatherThanDroppingIt() {
        ImpactQuery query = onlyQuery("impact", "--from-diff", "--diff-path", "src", "--diff-path", "");

        assertThat(query.diffSeeds().diffPaths()).containsExactly("src", "");
    }

    @Test
    void fromDiffIsValuelessSoItNeverSwallowsTheNextOptionAndOmittedRefsStayNull() {
        ImpactQuery bare = onlyQuery("impact", "--from-diff");
        ImpactQuery beforeFormat = onlyQuery("impact", "--from-diff", "--format", "json");

        assertThat(bare.diffSeeds()).isEqualTo(new DiffSeedRequest(null, null, null));
        assertThat(beforeFormat.diffSeeds()).isEqualTo(new DiffSeedRequest(null, null, null));
        assertThat(bare.modeConflict()).isFalse();
    }

    @Test
    void anIdsOptionThatRepeatsKeepsEveryValueInCommandLineOrder() {
        ImpactQuery query = onlyQuery("impact", "--ids", A, "--ids", B);

        assertThat(query.artifactIds()).containsExactly(A, B);
    }

    @Test
    void commasInsideAMethodSignatureBelongToTheIdNotTheList() {
        String twoParams = "java.method:com.acme.Loans#post(JsonCommand,Map<String,List<Long>>)";
        String arrays = "java.method:com.acme.Grid#fill(int[],String)";
        ImpactQuery query = onlyQuery("impact", "--ids", twoParams + "," + A, "--ids", arrays);

        assertThat(query.artifactIds()).containsExactly(twoParams, A, arrays);
    }

    @Test
    void aPositionalIdWithAnotherModeOrADiffArgumentReachesTheReadModelAsAModeConflict() {
        ImpactQuery withIds = onlyQuery("impact", A, "--ids", B);
        ImpactQuery withDiff = onlyQuery("impact", A, "--from-diff", "--head", "topic");
        ImpactQuery withBase = onlyQuery("impact", A, "--base", "main");
        ImpactQuery idsWithPath = onlyQuery("impact", "--ids", B, "--diff-path", "src");

        assertThat(withIds.modeConflict()).isTrue();
        assertThat(withIds.artifactId()).isEqualTo(A);
        assertThat(withIds.artifactIds()).containsExactly(B);
        assertThat(withDiff.modeConflict()).isTrue();
        assertThat(withDiff.diffSeeds()).isEqualTo(new DiffSeedRequest(null, "topic", null));
        // Without --from-diff a diff argument builds no diff request, so no git process can start.
        assertThat(withBase.modeConflict()).isTrue();
        assertThat(withBase.diffSeeds()).isNull();
        assertThat(idsWithPath.modeConflict()).isTrue();
        assertThat(idsWithPath.diffSeeds()).isNull();
        assertThat(idsWithPath.artifactIds()).containsExactly(B);
    }

    @Test
    void aPositionalIdAloneIsTheUnchangedSingleOriginQuery() {
        ImpactQuery query = onlyQuery("impact", A, "--max-depth", "2", "--cursor", "MTA=");

        assertThat(query.singleOrigin()).isTrue();
        assertThat(query.artifactId()).isEqualTo(A);
        assertThat(query.artifactIds()).isNull();
        assertThat(query.diffSeeds()).isNull();
        assertThat(query.controls().maxDepth()).isEqualTo(2);
        assertThat(query.cursor()).isEqualTo("MTA=");
    }

    @Test
    void withOriginModesReturnsTheSingleQueryItselfOnlyWhenNoOtherModeOrDiffArgumentIsGiven() {
        ImpactQuery single = new ImpactCommand(A, null, null, 8, 0.0, 10, 65_536).toQuery();

        assertThat(ImpactCommand.withOriginModes(single, null, false, null, null, null)).isSameAs(single);
        ImpactQuery headOnly = ImpactCommand.withOriginModes(single, null, false, null, "topic", null);
        assertThat(headOnly).isNotSameAs(single);
        assertThat(headOnly.modeConflict()).isTrue();
        assertThat(headOnly.artifactId()).isEqualTo(A);
        assertThat(headOnly.controls()).isSameAs(single.controls());
    }

    @Test
    void aBareImpactIsAUsageErrorThatNeverReachesTheFacade() {
        Capturing facade = new Capturing(null);

        CliTestFixture.Invocation inv = CliTestFixture.run(facade, "impact");

        assertThat(inv.exitCode()).isEqualTo(2);
        assertThat(inv.stderr()).isEqualTo("Missing required argument: artifact-id" + NL);
        assertThat(inv.stdout()).isEmpty();
        assertThat(facade.queries).isEmpty();
    }

    @Test
    void parseErrorsAreUsageErrorsWithTheirExactMessageAndNeverReachTheFacade() {
        List<List<String>> cases = List.of(
                List.of("Unknown option: --bogus (command: impact)", "impact", "--ids", A, "--bogus", "x"),
                List.of("Unknown option: --base-ref (command: impact)", "impact", A, "--base-ref", "main"),
                List.of("Unknown option: --seeds-from-diff (command: impact)", "impact", "--seeds-from-diff"),
                List.of("Missing value for --ids", "impact", "--ids"),
                List.of("Missing value for --base", "impact", "--from-diff", "--base", "--head", "topic"),
                List.of("Missing value for --diff-path", "impact", "--from-diff", "--diff-path"),
                List.of("Unexpected argument: true", "impact", "--from-diff", "true"),
                List.of("Unexpected argument: " + B, "impact", "--ids", A, B));

        for (List<String> example : cases) {
            Capturing facade = new Capturing(null);
            String[] argv = example.subList(1, example.size()).toArray(String[]::new);

            CliTestFixture.Invocation inv = CliTestFixture.run(facade, argv);

            assertThat(inv.exitCode()).as(String.join(" ", argv)).isEqualTo(2);
            assertThat(inv.stderr()).as(String.join(" ", argv)).isEqualTo(example.get(0) + NL);
            assertThat(facade.queries).as(String.join(" ", argv)).isEmpty();
        }
    }

    @Test
    void aMultiOriginReplyRendersThroughTheSharedImpactRendererInPlainText() {
        Capturing facade = new Capturing(multiReply());

        CliTestFixture.Invocation inv = CliTestFixture.run(facade, "impact", "--ids", A + "," + B, "--format", "plain");

        assertThat(inv.exitCode()).as(inv.stderr()).isZero();
        assertThat(inv.stdout()).isEqualTo("""
                # impact — origins=2 — 0 hop(s) — freshness=CURRENT

                Origins:
                - java.method:com.acme.A#a() — RESOLVED
                - java.method:com.acme.B#b() — NOT_FOUND

                [NONE] No impacted artifacts found.

                """);
    }

    private static ImpactResult multiReply() {
        return new ImpactResult(null, List.of(), GenerationFreshnessState.CURRENT, null, List.of(), null, null, null,
                null, null, new ImpactOrigins(ImpactOrigins.ORIGIN_CAP, List.of(
                        new ImpactOrigin(A, ImpactOrigin.RESOLVED, A, null, null, null, null),
                        new ImpactOrigin(B, ImpactOrigin.NOT_FOUND, null, null, null, null, null)), null));
    }

    /** Runs one {@code er} command that must succeed and returns the single query it sent to the facade. */
    private static ImpactQuery onlyQuery(String... argv) {
        Capturing facade = new Capturing(null);
        CliTestFixture.Invocation inv = CliTestFixture.run(facade, argv);
        assertThat(inv.exitCode()).as(String.join(" ", argv) + ": " + inv.stderr()).isZero();
        assertThat(facade.queries).as(String.join(" ", argv)).hasSize(1);
        return facade.queries.get(0);
    }

    /** The stub facade, recording every impact query; a null reply falls back to the stub's own empty answer. */
    private static final class Capturing extends CliTestFixture.StubFacade {
        private final List<ImpactQuery> queries = new ArrayList<>();
        private final ImpactResult reply;

        private Capturing(ImpactResult reply) {
            this.reply = reply;
        }

        @Override
        public ImpactResult impact(ImpactQuery query) {
            queries.add(query);
            return reply == null ? super.impact(query) : reply;
        }
    }
}
