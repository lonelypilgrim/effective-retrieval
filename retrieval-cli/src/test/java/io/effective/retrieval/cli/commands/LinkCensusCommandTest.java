package io.effective.retrieval.cli.commands;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import io.effective.retrieval.core.runtime.linkcensus.LinkTypeUtilizationReadModel;
import io.effective.retrieval.core.runtime.linkcensus.LinkTypeUtilizationReport;
import io.effective.retrieval.core.runtime.schema.LinkTypeGroupRegistry;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 371 — the {@code er link-census} operator surface.
 *
 * <p>Three properties carry the contract. First, "I could not look" and "there is nothing here" must
 * be different answers, each with a stable code — an empty census for a missing or corrupt manifest
 * would read as a measurement nobody made. Second, the two renderings are built from ONE payload, so
 * an operator quoting the table and a script reading the JSON cannot disagree. Third, the posture is
 * a real input: the ON and OFF readings are different numbers about different configurations, and the
 * consumed column has to move when the posture does.
 */
class LinkCensusCommandTest {

    private static final int OK = 0;
    private static final int USAGE = 2;
    private static final int FAILURE = 1;

    /** A manifest carrying exactly the link-type counts a case needs; every other field is inert. */
    private static String manifestJson(String generationId, Map<String, Integer> linkTypeCounts) {
        StringBuilder counts = new StringBuilder();
        linkTypeCounts.forEach((type, count) -> {
            if (counts.length() > 0) {
                counts.append(',');
            }
            counts.append('"').append(type).append("\":").append(count);
        });
        int linkCount = linkTypeCounts.values().stream().mapToInt(Integer::intValue).sum();
        return "{\"generationId\":\"" + generationId + "\",\"artifactCount\":3,\"kindCounts\":{},"
                + "\"pluginStatuses\":[],\"diagnostics\":[],\"diagnosticSummaries\":[],"
                + "\"completedAt\":\"2026-09-02T00:00:00Z\",\"rootOriginCounts\":{},\"profileRoots\":{},"
                + "\"linkCount\":" + linkCount + ",\"linkTypeCounts\":{" + counts + "},"
                + "\"activePlugins\":[],\"elapsedMillis\":1}";
    }

    private static Path writeManifest(Path projectRoot, String body) throws Exception {
        Path workspace = projectRoot.resolve(".effective-retrieval");
        Files.createDirectories(workspace);
        Path manifest = workspace.resolve("index-manifest.json");
        Files.writeString(manifest, body, StandardCharsets.UTF_8);
        return manifest;
    }

    private record Invocation(int exitCode, String stdout, String stderr) {
    }

    /** Drives the real {@link LinkCensusCommand#run} with no edge-type registry bound. */
    private static Invocation invoke(String... args) {
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        int exitCode;
        try (PrintStream out = new PrintStream(stdout, true, StandardCharsets.UTF_8);
             PrintStream err = new PrintStream(stderr, true, StandardCharsets.UTF_8)) {
            exitCode = LinkCensusCommand.run(args, null, out, err, OK, USAGE, FAILURE);
        }
        return new Invocation(exitCode, stdout.toString(StandardCharsets.UTF_8),
                stderr.toString(StandardCharsets.UTF_8));
    }

    private static LinkTypeSemanticContribution contribution(String pluginId,
                                                             Map<String, LinkTypeTier> tiers) {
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

    /**
     * A census over a fixture group registry — deliberately NOT the ServiceLoader scan. The posture
     * cell must assert the merge rule, and a scan that found nothing would make the ON reading equal
     * the OFF reading for a reason that has nothing to do with the rule under test.
     */
    private static LinkTypeUtilizationReport census(Map<String, LinkTypeTier> declared,
                                                    Map<String, Integer> manifestCounts,
                                                    boolean semanticGroupExpand) {
        LinkTypeUtilizationReadModel readModel = new LinkTypeUtilizationReadModel(
                new LinkTypeGroupRegistry(List.of(contribution("fixture", declared)),
                        LinkTypeGroupRegistry.OwnershipOracle.permissive()));
        RetrievalControls controls = RetrievalControls.defaults()
                .withGraphExpand(true)
                .withSemanticGroupExpand(semanticGroupExpand);
        return readModel.census(declared.keySet(), manifestCounts, Set.of(), Map.of(), false,
                "gen-fixture", controls);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> row(Map<String, Object> payload, String linkType) {
        return ((List<Map<String, Object>>) payload.get("rows")).stream()
                .filter(r -> linkType.equals(r.get("linkType")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no census row for " + linkType));
    }

    // ------------------------------------------------------------------ parsing

    @Nested
    @DisplayName("option parsing")
    class Parsing {

        @Test
        @DisplayName("both spellings of --project-root parse, and the flags default off")
        void bothSpellingsParse() {
            LinkCensusCommand.Options spaced = LinkCensusCommand.parse(
                    new String[] {"--project-root", "/srv/x", "--json", "--semantic-group-expand"});
            LinkCensusCommand.Options equals = LinkCensusCommand.parse(
                    new String[] {"--project-root=/srv/x", "--json", "--semantic-group-expand"});

            assertThat(spaced.projectRoot()).isEqualTo(Path.of("/srv/x"));
            assertThat(spaced.json()).isTrue();
            assertThat(spaced.semanticGroupExpand()).isTrue();
            assertThat(spaced.error()).isNull();
            assertThat(equals.projectRoot()).isEqualTo(spaced.projectRoot());
            assertThat(equals.json()).isTrue();
            assertThat(equals.semanticGroupExpand()).isTrue();
            assertThat(equals.error()).isNull();
        }

        @Test
        @DisplayName("bare invocation: no root, human output, posture OFF")
        void defaultsAreTheShippedPosture() {
            LinkCensusCommand.Options options = LinkCensusCommand.parse(new String[] {});

            assertThat(options.projectRoot()).isNull();
            assertThat(options.json()).isFalse();
            assertThat(options.semanticGroupExpand()).isFalse();
            assertThat(options.error()).isNull();
        }

        @Test
        @DisplayName("an unknown option is rejected, never silently ignored")
        void unknownOptionIsRejected() {
            assertThat(LinkCensusCommand.parse(new String[] {"--json", "--nope"}).error())
                    .isEqualTo("Unknown option: --nope");

            Invocation invocation = invoke("--nope");
            assertThat(invocation.exitCode()).isEqualTo(USAGE);
            assertThat(invocation.stdout()).isEmpty();
            assertThat(invocation.stderr().strip()).isEqualTo("Unknown option: --nope");
        }

        @Test
        @DisplayName("an explicit --project-root wins over the environment/working-directory fallback")
        void explicitRootWins(@TempDir Path dir) {
            assertThat(LinkCensusCommand.resolveRoot(dir))
                    .isEqualTo(dir.toAbsolutePath().normalize());
            assertThat(LinkCensusCommand.resolveRoot(null))
                    .isNotEqualTo(dir.toAbsolutePath().normalize());
        }
    }

    // -------------------------------------------------------------- unhappy paths

    @Nested
    @DisplayName("unhappy paths are coded errors, never an empty census")
    class UnhappyPaths {

        @Test
        @DisplayName("no bound index -> link-census.not_indexed, naming both artifacts")
        void missingManifestIsCoded(@TempDir Path dir) {
            Invocation invocation = invoke("--project-root", dir.toString(), "--json");

            assertThat(invocation.exitCode()).isEqualTo(FAILURE);
            assertThat(invocation.stdout())
                    .as("an empty census would read as 'no link types', which is a different fact")
                    .isEmpty();
            assertThat(invocation.stderr()).startsWith("link-census.not_indexed: ");
            assertThat(invocation.stderr())
                    .contains(dir.resolve(".effective-retrieval").resolve("index-manifest.json").toString())
                    .contains(dir.resolve(".effective-retrieval").resolve("graph-snapshot.json").toString());
            assertThat(LinkCensusCommand.CODE_NOT_INDEXED).isEqualTo("link-census.not_indexed");
        }

        @Test
        @DisplayName("present but unreadable -> link-census.manifest_unreadable")
        void unreadableManifestIsCoded(@TempDir Path dir) throws Exception {
            Path manifest = writeManifest(dir, "{not json at all");

            Invocation invocation = invoke("--project-root", dir.toString());

            assertThat(invocation.exitCode()).isEqualTo(FAILURE);
            assertThat(invocation.stdout()).isEmpty();
            assertThat(invocation.stderr()).startsWith("link-census.manifest_unreadable: ");
            assertThat(invocation.stderr()).contains(manifest.toString());
            assertThat(LinkCensusCommand.CODE_MANIFEST_UNREADABLE)
                    .isEqualTo("link-census.manifest_unreadable");
        }

        @Test
        @DisplayName("the two failures do not share a code")
        void theTwoFailuresAreDistinguishable() {
            assertThat(LinkCensusCommand.CODE_NOT_INDEXED)
                    .isNotEqualTo(LinkCensusCommand.CODE_MANIFEST_UNREADABLE);
        }
    }

    // ------------------------------------------------------------------ rendering

    @Nested
    @DisplayName("rendering")
    class Rendering {

        @Test
        @DisplayName("a readable manifest censuses its link types, header and headlines included")
        void readableManifestProducesACensus(@TempDir Path dir) throws Exception {
            Map<String, Integer> counts = new LinkedHashMap<>();
            counts.put("calls", 12);
            counts.put("reads", 0);
            writeManifest(dir, manifestJson("gen-77", counts));

            Invocation invocation = invoke("--project-root", dir.toString());

            assertThat(invocation.exitCode()).isEqualTo(OK);
            assertThat(invocation.stderr()).isEmpty();
            assertThat(invocation.stdout())
                    .contains("schema               : " + LinkTypeUtilizationReadModel.SCHEMA)
                    .contains("generationId         : gen-77")
                    .contains("snapshot generationId: " + LinkCensusCommand.SNAPSHOT_GENERATION_NOT_READ)
                    .contains("semanticGroupExpand  : false")
                    .contains("link types (rows)    : 2")
                    .contains("GENERATION-BOUND")
                    .contains("LIVE at census time")
                    .contains("headline counts (population: 2 link types)")
                    .contains("orphanCount : ")
                    .contains("of 2")
                    .contains("[NOT_COUNTED]");
        }

        @Test
        @DisplayName("the two renderings carry identical numbers")
        void jsonAndTableAgree(@TempDir Path dir) throws Exception {
            Map<String, Integer> counts = new LinkedHashMap<>();
            counts.put("calls", 12);
            counts.put("reads", 0);
            writeManifest(dir, manifestJson("gen-77", counts));

            Invocation table = invoke("--project-root", dir.toString());
            Invocation json = invoke("--project-root", dir.toString(), "--json");

            assertThat(json.exitCode()).isEqualTo(OK);
            // Both renderings read one payload, so the numbers are the same numbers by construction.
            assertThat(json.stdout())
                    .contains("\"generationId\":\"gen-77\"")
                    .contains("\"rowCount\":2")
                    .contains("\"semanticGroupExpand\":false")
                    .contains("\"producedCount\":12")
                    .contains("\"producedCount\":0")
                    .contains("\"survivingState\":\"NOT_COUNTED\"");
            assertThat(table.stdout()).contains("produced   : 12").contains("produced   : 0");
        }

        @Test
        @DisplayName("an orphan row survives strict JSON's empty-collection omission")
        void orphanRowsSurviveStrictJson(@TempDir Path dir) throws Exception {
            Map<String, Integer> counts = new LinkedHashMap<>();
            counts.put("nobody.follows.me", 4);
            writeManifest(dir, manifestJson("gen-88", counts));

            Invocation invocation = invoke("--project-root", dir.toString(), "--json");

            assertThat(invocation.exitCode()).isEqualTo(OK);
            // followedBy is empty and IS omitted by CliJson; the count and the flag are what keep the
            // orphan headline checkable against the row it was counted from.
            assertThat(invocation.stdout())
                    .contains("\"followedByCount\":0")
                    .contains("\"orphaned\":true")
                    .contains("\"orphanCount\":1");
        }

        @Test
        @DisplayName("a null tier renders as an explicit '(none declared)', not a blank cell")
        void nullTierIsExplicit(@TempDir Path dir) throws Exception {
            writeManifest(dir, manifestJson("gen-99", Map.of("nobody.declares.me", 1)));

            assertThat(invoke("--project-root", dir.toString()).stdout())
                    .contains("tier       : (none declared)")
                    .contains("plugin     : (none declared)");
        }
    }

    // ------------------------------------------------------------------- postures

    @Nested
    @DisplayName("the posture is a real input")
    class Postures {

        /**
         * {@code understands} is declared into a followed tier by the fixture plugin and carries no
         * explicit entry in the frozen packet policy, so it is followed only when the posture is ON.
         */
        private static final Map<String, LinkTypeTier> DECLARED =
                Map.of("fixture.declared.type", LinkTypeTier.STRUCTURAL_STRONG);

        @Test
        @DisplayName("the posture reaches the report, and does NOT move the packet columns")
        void thePostureReachesTheReportWithoutMovingPacketColumns() {
            // This cell asserted the OPPOSITE until the final diff review. It expected
            // ["packet-understand", "packet-modify"] once the posture was ON — which was the census
            // over-claiming: assemble_related_context accepts no retrieval controls at all (ROADMAP
            // #119), so packet expansion could never widen in production and the census was reporting
            // consumers for a type production scores 0. The widening API was removed; this is now the
            // pin that it stays removed.
            //
            // The retrieval-cli test classpath carries no plugins, so the APPENDIX column cannot move
            // here either. That behaviour is asserted where plugins exist, in
            // io.effective.retrieval.tests.CensusSabotageTest.
            Map<String, Integer> counts = Map.of("fixture.declared.type", 7);

            Map<String, Object> off = LinkCensusCommand.payload(
                    census(DECLARED, counts, false), 1, Path.of("m.json"), Path.of("s.json"), List.of());
            Map<String, Object> on = LinkCensusCommand.payload(
                    census(DECLARED, counts, true), 1, Path.of("m.json"), Path.of("s.json"), List.of());

            assertThat(off.get("semanticGroupExpand")).isEqualTo(false);
            assertThat(on.get("semanticGroupExpand"))
                    .as("the flag must reach the report even where it changes no column, or an operator "
                            + "cannot tell which posture a reading was taken under")
                    .isEqualTo(true);

            for (Map<String, Object> report : List.of(off, on)) {
                Map<String, Object> r = row(report, "fixture.declared.type");
                assertThat(r.get("followedBy"))
                        .as("a declared type must never be reported as followed by packet expansion, "
                                + "which has no widening path")
                        .isEqualTo(List.of());
                assertThat(r.get("followedByCount")).isEqualTo(0);
                assertThat(r.get("orphaned")).isEqualTo(true);
            }

            assertThat(off.get("orphanCount")).isEqualTo(1L);
            assertThat(on.get("orphanCount")).isEqualTo(1L);
            assertThat(off.get("rowCount")).isEqualTo(on.get("rowCount")).isEqualTo(1);
        }

        @Test
        @DisplayName("--semantic-group-expand reaches the report through the real run() path")
        void theFlagReachesTheReport(@TempDir Path dir) throws Exception {
            writeManifest(dir, manifestJson("gen-101", Map.of("calls", 3)));

            Invocation off = invoke("--project-root", dir.toString(), "--json");
            Invocation on = invoke("--project-root", dir.toString(), "--json",
                    "--semantic-group-expand");

            assertThat(off.stdout()).contains("\"semanticGroupExpand\":false");
            assertThat(on.stdout()).contains("\"semanticGroupExpand\":true");
        }

        @Test
        @DisplayName("every published headline is emitted beside its population")
        void headlinesCarryTheirPopulation() {
            Map<String, Object> payload = LinkCensusCommand.payload(
                    census(DECLARED, Map.of("fixture.declared.type", 7), false), 1,
                    Path.of("m.json"), Path.of("s.json"), List.of());

            assertThat(payload).containsKeys("rowCount", "orphanCount", "unintentionalOrphanCount",
                    "producedButNotSurvivingCount", "undeclaredCount", "producerInactiveCount",
                    "declaredTierCount");
            assertThat(payload.get("declaredTierCount")).isEqualTo(1L);
            assertThat(LinkCensusCommand.renderTable(payload))
                    .contains("headline counts (population: 1 link types)")
                    .contains("declaredTierCount : 1 of 1");
        }
    }

    @org.junit.jupiter.api.Nested
    @DisplayName("counts whose input was never obtained")
    class UnmeasuredCounts {

        @Test
        @DisplayName("a structurally-zero count is NOT_MEASURED with a reason, never 0")
        void unmeasurableCountsAreNotPublishedAsZero() {
            // The final Opus review's finding, and the feature's fourth vacuity. The CLI passes no
            // snapshot counts and no inactive-plugin set, so producedButNotSurviving can never be true
            // and INACTIVE_PLUGIN is unreachable. Printing either as `0` asserts an absence -- "no link
            // type is fully pruned before the snapshot" -- which the census is forbidden from claiming
            // and which this feature's own evidence contradicts (110,010 -> 74,798 on openmrs-core).
            Map<String, Object> payload = LinkCensusCommand.payload(
                    census(Map.of("t", LinkTypeTier.WEAK), Map.of("t", 5), false),
                    1, Path.of("m.json"), Path.of("s.json"), List.of());

            assertThat(payload.get("producedButNotSurvivingCount"))
                    .isEqualTo(LinkCensusCommand.NOT_MEASURED);
            assertThat(payload.get("producedButNotSurvivingUnmeasuredReason"))
                    .isEqualTo("snapshot not read");
            assertThat(payload.get("producerInactiveCount"))
                    .isEqualTo(LinkCensusCommand.NOT_MEASURED);
            assertThat(payload.get("producerInactiveUnmeasuredReason"))
                    .isEqualTo("inactive-plugin set not resolved");
        }

        @Test
        @DisplayName("counts that WERE measurable still publish their number")
        void measurableCountsStillPublishNumbers() {
            // Paired deliberately: asserting only that two counts read NOT_MEASURED would also pass if
            // every count were NOT_MEASURED, which would make the census useless in a different way.
            Map<String, Object> payload = LinkCensusCommand.payload(
                    census(Map.of("t", LinkTypeTier.WEAK), Map.of("t", 5), false),
                    1, Path.of("m.json"), Path.of("s.json"), List.of());

            assertThat(payload.get("orphanCount")).isEqualTo(1L);
            assertThat(payload.get("declaredTierCount")).isEqualTo(1L);
            assertThat(payload.get("undeclaredCount")).isEqualTo(0L);
        }

        @Test
        @DisplayName("the human table prints the reason, not a bare zero")
        void theHumanTableShowsTheReason() {
            Map<String, Object> payload = LinkCensusCommand.payload(
                    census(Map.of("t", LinkTypeTier.WEAK), Map.of("t", 5), false),
                    1, Path.of("m.json"), Path.of("s.json"), List.of());
            assertThat(LinkCensusCommand.renderTable(payload))
                    .contains("producedButNotSurvivingCount : NOT_MEASURED (snapshot not read)")
                    .doesNotContain("producedButNotSurvivingCount : 0 of");
        }

        @Test
        @DisplayName("all THREE posture bits are published, not only the one the operator sets")
        void allPostureBitsArePublished() {
            // The consumed column depends on graphExpand and implExpand too. This command fixes them
            // (true / false), which is why implements/overrides/extends read as orphaned. Naming only
            // semanticGroupExpand would leave two assumptions invisible behind a published number.
            Map<String, Object> payload = LinkCensusCommand.payload(
                    census(Map.of("t", LinkTypeTier.WEAK), Map.of("t", 5), false),
                    1, Path.of("m.json"), Path.of("s.json"), List.of());

            assertThat(payload).containsEntry("semanticGroupExpand", false)
                    .containsEntry("graphExpand", true)
                    .containsEntry("implExpand", false);
        }
    }
}
