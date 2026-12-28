package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/**
 * Feature 194 (FR-016, adjudicated I2/D8): the durable uniform `--project-root` contract over the
 * production roster {@code JavaRetrievalCli.commandNames()}. A hand-maintained TEST-scope
 * classification map whose keyset MUST equal the roster exactly (both directions — the 176/186
 * "pin exact membership" lesson), with every reject-class member's behavior probed through the
 * REAL {@code execute(...)} dispatch (both flag spellings), the `index status|diagnose`
 * sub-spellings, a dispatch-reachability probe, the q value-form supersession (PQ-2), and the T3
 * negative test proving the keyset gate bites.
 */
class ProjectRootFlagContractTest {

    private enum Classification { HONORS, POSITIONAL, REJECTS_WORKSPACE, REJECTS_GENERIC }

    /** The single classification artifact — keyset pinned against the production roster. */
    private static final Map<String, Classification> CLASSIFICATION = buildClassification();

    private static Map<String, Classification> buildClassification() {
        Map<String, Classification> map = new LinkedHashMap<>();
        // HONORS (11 roster names / 12 flag read sites — only snapshot export/import honor the flag):
        for (String name : new String[] {"source-search", "architecture", "test-coverage",
                "fix-context", "risk", "related-context", "get-fragment", "validate-refactoring",
                "recommend-tests", "snapshot",
                "link-census"}) { // Feature 371 — reads the bound index's manifest.
            map.put(name, Classification.HONORS);
        }
        // POSITIONAL root (2 roster names; 4 dispatch spellings probed by IndexGuardCliTest):
        map.put("index", Classification.POSITIONAL);
        map.put("switch-project", Classification.POSITIONAL);
        // REJECTS — workspace-read (18):
        for (String name : new String[] {"search", "get", "describe-structure", "cluster-info",
                "cluster-for-artifact", "describe-cluster", "list-clusters", "trace", "traverse",
                "impact", "explain", "trace-boundary-flow", "trace-from-entrypoint",
                "trace-from-table", "find-unreferenced", "smells", "check-facts",
                "explain-stack-trace", "status", "agent-lookup", "agent-project",
                "structural-search", "resolve"}) { // Feature 272/292/321: reads the bound indexed workspace.
            map.put(name, Classification.REJECTS_WORKSPACE);
        }
        // REJECTS — index-independent (6; loc keeps its pre-existing `Unknown option` shape):
        // Feature 267: the `workflow` command was retired.
        // Feature 370: mcp-trace reads trace files from --dir and never opens an indexed workspace.
        for (String name : new String[] {"q", "loc", "diagnostics", "plugins",
                "tool-docs", "mcp-trace", "agent-route"}) {
            map.put(name, Classification.REJECTS_GENERIC);
        }
        return map;
    }

    private static final String[] FLAG_SPELLINGS = {"--project-root", "--project-root=/srv/x"};

    // ---------------------------------------------------------------
    // Keyset gate — both directions, exact membership (FR-016)
    // ---------------------------------------------------------------

    @Test
    void classificationKeysetEqualsTheProductionRosterExactly() {
        Set<String> roster = new JavaRetrievalCli().commandNames();
        assertThat(CLASSIFICATION.keySet())
                .as("every roster command classified AND no stale classification entries")
                .containsExactlyInAnyOrderElementsOf(roster);
        // Feature 267: the `workflow` command retired -> 35; Feature 272: + structural-search -> 36;
        // Feature 292: + resolve -> 37; Feature 321: + check-facts -> 38; Feature 370: + mcp-trace -> 39.
        assertThat(roster).hasSize(43);
        assertThat(CLASSIFICATION.values())
                .filteredOn(c -> c == Classification.HONORS).hasSize(11);
        assertThat(CLASSIFICATION.values())
                .filteredOn(c -> c == Classification.POSITIONAL).hasSize(2);
        assertThat(CLASSIFICATION.values())
                .filteredOn(c -> c == Classification.REJECTS_WORKSPACE).hasSize(23);
        assertThat(CLASSIFICATION.values())
                .filteredOn(c -> c == Classification.REJECTS_GENERIC).hasSize(7);
    }

    @Test
    void anUnclassifiedSyntheticCommandRedensTheKeysetGate() {
        // T3 (176 lesson "pin exact membership"): adding a roster-visible command without
        // classifying it MUST fail the keyset-equality assertion — proven by the inverse here.
        Set<String> rosterPlusNewCommand = new TreeSet<>(new JavaRetrievalCli().commandNames());
        rosterPlusNewCommand.add("zz-unclassified");
        assertThat(CLASSIFICATION.keySet())
                .as("the keyset gate must bite for an unclassified command")
                .isNotEqualTo(rosterPlusNewCommand);
    }

    // ---------------------------------------------------------------
    // Behavior probes through the REAL dispatch
    // ---------------------------------------------------------------

    @Test
    void everyWorkspaceReadCommandRejectsBothSpellingsWithThePinnedMessage() {
        CLASSIFICATION.forEach((command, classification) -> {
            if (classification != Classification.REJECTS_WORKSPACE) {
                return;
            }
            for (String spelling : FLAG_SPELLINGS) {
                Invocation invocation = invoke(command, spelling, "/srv/x");
                assertThat(invocation.exitCode()).as("%s %s", command, spelling).isEqualTo(2);
                assertThat(invocation.stdout()).as("%s: no command output", command).isEmpty();
                assertThat(invocation.stderr().strip()).isEqualTo(
                        command + " does not accept --project-root. It reads the workspace bound to "
                                + "the current directory (or EFFECTIVE_RETRIEVAL_ROOT, or the last "
                                + "switch-project). Bind first: er switch-project <path> — then re-run, "
                                + "or use a command that accepts --project-root (e.g. fix-context, "
                                + "architecture).");
            }
        });
    }

    @Test
    void everyIndexIndependentCommandRejectsBothSpellingsWithTheGenericMessage() {
        CLASSIFICATION.forEach((command, classification) -> {
            if (classification != Classification.REJECTS_GENERIC || "loc".equals(command)) {
                return;
            }
            for (String spelling : FLAG_SPELLINGS) {
                Invocation invocation = invoke(command, spelling, "/srv/x");
                assertThat(invocation.exitCode()).as("%s %s", command, spelling).isEqualTo(2);
                assertThat(invocation.stdout()).as("%s: no command output", command).isEmpty();
                assertThat(invocation.stderr().strip()).isEqualTo(
                        command + " does not accept --project-root (it does not read an indexed "
                                + "workspace). Remove the flag.");
            }
        });
    }

    @Test
    void locKeepsItsPreExistingUnknownOptionRejectionForBothSpellings() {
        for (String spelling : FLAG_SPELLINGS) {
            Invocation invocation = invoke("loc", spelling, "/srv/x");
            assertThat(invocation.exitCode()).as("loc %s", spelling).isEqualTo(2);
            assertThat(invocation.stderr()).contains("Unknown option: --project-root");
        }
    }

    @Test
    void indexStatusAndIndexDiagnoseSubSpellingsRejectWithTheCanonicalNames() {
        // D7 seam 2: these route through indexFamily WITHOUT re-entering execute().
        Invocation status = invoke("index", "status", "--project-root", "/srv/x");
        assertThat(status.exitCode()).isEqualTo(2);
        assertThat(status.stderr()).startsWith("status does not accept --project-root. It reads the "
                + "workspace");

        Invocation diagnose = invoke("index", "diagnose", "--project-root=/srv/x");
        assertThat(diagnose.exitCode()).isEqualTo(2);
        assertThat(diagnose.stderr()).startsWith("diagnostics does not accept --project-root (it does "
                + "not read an indexed workspace)");
    }

    @Test
    void qValueFormNowYieldsTheGenericRejectionSupersedingTrailingInput() {
        // PQ-2 pinned supersession: today's `trailing_input` outcome for the value-form is
        // deliberately replaced by the FR-015 rejection (the flag is seen before the positional).
        Invocation invocation = invoke("q", "--project-root", "/srv/x", "(find PatientService)");
        assertThat(invocation.exitCode()).isEqualTo(2);
        assertThat(invocation.stderr().strip()).isEqualTo(
                "q does not accept --project-root (it does not read an indexed workspace). Remove the "
                        + "flag.");
        assertThat(invocation.stderr()).doesNotContain("trailing_input");
        assertThat(invocation.stdout()).isEmpty();
    }

    @Test
    void qCompiledArgvForTheHonoredRiskCommandStillCarriesProjectRootUnrejected() {
        // The 184 compile path re-dispatches to `risk` (HONORS) — the rejection must not fire on
        // the compiler's internal argv. The unbound fixture facade fails later for OTHER reasons;
        // the contract here is purely "no rejection text".
        Invocation invocation = invoke("q", "(risk PSImpl#save :projectRoot `/srv/x`)");
        assertThat(invocation.stderr()).doesNotContain("does not accept --project-root");
    }

    @Test
    void everyHonoredCommandPassesTheFlagThroughWithoutRejectionText() {
        CLASSIFICATION.forEach((command, classification) -> {
            if (classification != Classification.HONORS) {
                return;
            }
            for (String spelling : FLAG_SPELLINGS) {
                Invocation invocation = invoke(command, spelling, "/nonexistent-194-probe");
                assertThat(invocation.stderr())
                        .as("%s must not reject --project-root (FR-017)", command)
                        .doesNotContain("does not accept --project-root");
            }
        });
    }

    @Test
    void everyClassifiedCommandIsReachableThroughTheRealDispatch() {
        // Reachability probe: every roster name has a switch case — no probe may print
        // "Unknown command:".
        CLASSIFICATION.keySet().forEach(command -> {
            Invocation invocation = invoke(command, "--project-root", "/nonexistent-194-probe");
            assertThat(invocation.stderr())
                    .as("%s must have a dispatch case", command)
                    .doesNotContain("Unknown command:");
        });
    }

    // ---------------------------------------------------------------
    // helpers
    // ---------------------------------------------------------------

    private static Invocation invoke(String... args) {
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        int exitCode = JavaRetrievalCli.execute(args, CliEntrypointFixture.facade(),
                new PrintStream(stdout, true, StandardCharsets.UTF_8),
                new PrintStream(stderr, true, StandardCharsets.UTF_8));
        return new Invocation(exitCode, stdout.toString(StandardCharsets.UTF_8),
                stderr.toString(StandardCharsets.UTF_8));
    }

    private record Invocation(int exitCode, String stdout, String stderr) {
    }
}
