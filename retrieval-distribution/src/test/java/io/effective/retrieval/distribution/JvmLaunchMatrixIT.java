package io.effective.retrieval.distribution;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 368 — SC-004's seven cells and SC-005's both-polarity arms, through BOTH of M2.0's arms,
 * reconciled per cell.
 *
 * <p>The oracle is split because a single stderr-only jar launch cannot discharge SC-004: FR-006 makes
 * cells (ii) and (vi) SILENT, and G9/FR-023 keep {@code MaxRAMPercentage} off every diagnostic line — so
 * a stderr-only IT reads identical bytes whether that observation exists or not and CANNOT fail sabotage
 * (viii)'s "drop the observation" direction at all.
 *
 * <ul>
 *   <li><b>structured</b> — {@code -cp <shaded jar>:<test-classes> JvmGateProbeMain CLI}, reading the
 *       whole {@code Report} as JSON from the probe's own stdout. Every "asserted reading" comes from
 *       here, silent cells included.</li>
 *   <li><b>diagnostic</b> — {@code -jar <jar> diagnostics}, stdin from an empty file, reading polarity
 *       from stderr. {@code diagnostics} is pinned because it needs no index and no facade and returns
 *       {@code OK} immediately; a {@code serve} launch without canned input would block to the timeout.</li>
 * </ul>
 *
 * <p>Reconciliation is mandatory: the set of codes on the jar's stderr must EQUAL the set of codes in the
 * structured record for the same cell, or the probe could drift from the shipped jar and neither arm
 * would notice. The probe's entry point is pinned to {@code CLI} to match the diagnostic arm's launch.
 *
 * <p><b>Host-independence:</b> any cell asserting the ABSENCE of a heap diagnostic pins the heap with an
 * explicit {@code -Xmx}. The four ergonomic cells assert the flag codes exactly and say nothing either
 * way about {@code er.jvm.heap-below-advisory} — read as an exact whole-code-set they would forbid a
 * legal heap advisory and pass only on a 64 GiB host.
 */
class JvmLaunchMatrixIT {

    private static final String COMPACT = "-XX:+UseCompactObjectHeaders";
    private static final String DEDUP = "-XX:+UseStringDeduplication";
    private static final String FLAG_ABSENT = "er.jvm.flag-absent";
    private static final String HEAP_BELOW = "er.jvm.heap-below-advisory";
    private static final Pattern CODE = Pattern.compile("^(er\\.jvm\\.[a-z-]+):", Pattern.MULTILINE);

    @TempDir
    Path tmp;

    private Path emptyStdin() throws IOException {
        Path file = tmp.resolve("empty.stdin");
        if (!Files.exists(file)) {
            Files.writeString(file, "");
        }
        return file;
    }

    private Path targetDir() {
        return Path.of(System.getProperty("distribution.target.dir"));
    }

    /** The diagnostic arm: polarity, read from the shipped jar's stderr. */
    private SubprocessRunner.Result diagnosticArm(List<String> flags, String label) throws Exception {
        return SubprocessRunner.run(SubprocessRunner.resolveJavaLauncher(),
                SubprocessRunner.resolveShadedJar(targetDir()), flags, Map.of(), emptyStdin(),
                Files.createDirectories(tmp.resolve("cwd-" + label)),
                tmp.resolve(label + ".out"), tmp.resolve(label + ".err"), "diagnostics");
    }

    /** The structured arm: the whole Report, read as JSON from the probe's own stdout. */
    private JsonNode structuredArm(List<String> flags, String label) throws Exception {
        String classpath = SubprocessRunner.resolveShadedJar(targetDir()) + java.io.File.pathSeparator
                + targetDir().resolve("test-classes");
        SubprocessRunner.Result result = SubprocessRunner.runOnClasspath(
                SubprocessRunner.resolveJavaLauncher(), classpath,
                "io.effective.retrieval.distribution.JvmGateProbeMain", flags, Map.of(), emptyStdin(),
                Files.createDirectories(tmp.resolve("probe-" + label)),
                tmp.resolve(label + ".probe.out"), tmp.resolve(label + ".probe.err"), "CLI");
        assertThat(result.exitCode())
                .as("the probe must start and complete. stderr:\n%s", result.stderr()).isZero();
        return new ObjectMapper().readTree(result.stdout());
    }

    private static Set<String> codesIn(String stderr) {
        Set<String> codes = new LinkedHashSet<>();
        Matcher matcher = CODE.matcher(stderr);
        while (matcher.find()) {
            codes.add(matcher.group(1));
        }
        return codes;
    }

    private static Set<String> codesIn(JsonNode report) {
        Set<String> codes = new LinkedHashSet<>();
        report.path("diagnostics").forEach(node -> codes.add(node.path("code").asText()));
        return codes;
    }

    private static List<String> flagCodes(Set<String> codes) {
        List<String> flags = new ArrayList<>(codes);
        flags.remove(HEAP_BELOW);
        return flags;
    }

    private static JsonNode flag(JsonNode report, String name) {
        for (JsonNode candidate : report.path("flags")) {
            if (candidate.path("name").asText().equals(name)) {
                return candidate;
            }
        }
        throw new AssertionError("no observation for " + name + " in " + report);
    }

    /** Runs one cell through both arms and reconciles their code sets. Returns the structured record. */
    private JsonNode cell(String label, List<String> flags) throws Exception {
        JsonNode report = structuredArm(flags, label);
        SubprocessRunner.Result diagnostic = diagnosticArm(flags, label);
        assertThat(codesIn(diagnostic.stderr()))
                .as("cell (%s): the codes on the shipped jar's stderr must EQUAL the codes in the "
                        + "structured record, or the probe has drifted from the jar and neither arm would "
                        + "notice", label)
                .isEqualTo(codesIn(report));
        return report;
    }

    @Test
    void cellIReadsBothFlagsPresentAndOffAndEmitsOneFlagAbsentPerFlag() throws Exception {
        JsonNode report = cell("i", List.of());

        assertThat(flag(report, "UseCompactObjectHeaders").path("state").asText()).isEqualTo("PRESENT");
        assertThat(flag(report, "UseCompactObjectHeaders").path("value").asText()).isEqualTo("false");
        assertThat(flag(report, "UseCompactObjectHeaders").path("origin").asText()).isEqualTo("DEFAULT");
        assertThat(flag(report, "UseStringDeduplication").path("value").asText()).isEqualTo("false");
        assertThat(report.path("heap").path("origin").asText()).isEqualTo("ERGONOMIC");
        assertThat(flagCodes(codesIn(report)))
                .as("SC-005 flag arm, positive polarity — and the assertion that forbids a THIRD code. "
                        + "The per-diagnostic reading below filters to FLAG_ABSENT, so it cannot see a "
                        + "promoted MaxRAMPercentage closer (sabotage viii-a); this one can, and the "
                        + "T053 re-run caught its removal")
                .containsExactly(FLAG_ABSENT);
        assertThat(messageAndRemedyFor(report, FLAG_ABSENT))
                .as("SC-004 / SC-005, positive polarity: EXACTLY ONE flag-absent diagnostic per closer "
                        + "flag, each naming its own flag and its own remedy. Read as a SET of codes, one "
                        + "diagnostic and two are indistinguishable, and the size assertion that used to "
                        + "close that gap equalled diagnostics.size() for every reachable report — the heap "
                        + "code is emitted at most once — so it could never fail and the per-closer "
                        + "requirement was pinned only in-process. Filtered to FLAG_ABSENT, so a legal heap "
                        + "advisory on a small host still cannot break a cell that says nothing about it")
                .containsExactly(
                        List.of("UseCompactObjectHeaders is available on this JVM and is not enabled",
                                "add -XX:+UseCompactObjectHeaders to JAVA_OPTS, or launch through "
                                        + "./index.sh"),
                        List.of("UseStringDeduplication is available on this JVM and is not enabled",
                                "add -XX:+UseStringDeduplication to JAVA_OPTS, or launch through "
                                        + "./index.sh"));
    }

    /** The diagnostics carrying {@code code}, in order, as {@code [message, remedy]} pairs. */
    private static List<List<String>> messageAndRemedyFor(JsonNode report, String code) {
        List<List<String>> entries = new ArrayList<>();
        for (JsonNode diagnostic : report.path("diagnostics")) {
            if (diagnostic.path("code").asText().equals(code)) {
                entries.add(List.of(diagnostic.path("message").asText(),
                        diagnostic.path("remedy").asText()));
            }
        }
        return entries;
    }

    @Test
    void cellIiWithBothFlagsSetEmitsZeroFlagDiagnostics() throws Exception {
        JsonNode report = cell("ii", List.of(COMPACT, DEDUP));

        assertThat(flag(report, "UseCompactObjectHeaders").path("value").asText()).isEqualTo("true");
        assertThat(flag(report, "UseCompactObjectHeaders").path("origin").asText()).isEqualTo("VM_CREATION");
        assertThat(flag(report, "UseStringDeduplication").path("origin").asText()).isEqualTo("VM_CREATION");
        assertThat(flagCodes(codesIn(report)))
                .as("SC-005 flag arm, NEGATIVE polarity — a gate that warns unconditionally fails here")
                .isEmpty();
    }

    @Test
    void cellIiiWithThreeGibHeapQuotesTheExactByteCountAndTheThreshold() throws Exception {
        JsonNode report = cell("iii", List.of("-Xmx3g"));

        assertThat(report.path("heap").path("maxHeapBytes").asLong()).isEqualTo(3_221_225_472L);
        assertThat(report.path("heap").path("origin").asText()).isEqualTo("VM_CREATION");
        assertThat(report.path("heap").path("belowAdvisoryThreshold").asBoolean()).isTrue();
        assertThat(codesIn(report)).containsExactlyInAnyOrder(FLAG_ABSENT, HEAP_BELOW);
        assertThat(report.toString())
                .contains("maximum heap is 3221225472 bytes, below the 4294967296-byte advisory threshold");
    }

    @Test
    void cellVIsTheHeapArmInIsolationWithNoFlagViolationPresent() throws Exception {
        JsonNode report = cell("v", List.of(COMPACT, DEDUP, "-Xmx3g"));

        assertThat(codesIn(report))
                .as("sabotage (v): a gate whose heap advisory is dead code fails HERE and nowhere else")
                .containsExactly(HEAP_BELOW);
        assertThat(report.path("heap").path("maxHeapBytes").asLong()).isEqualTo(3_221_225_472L);
    }

    @Test
    void cellViPinsTheStrictlyLessThanBoundaryAtExactlyFourGibibytes() throws Exception {
        JsonNode report = cell("vi", List.of(COMPACT, DEDUP, "-Xmx4g"));

        assertThat(report.path("heap").path("maxHeapBytes").asLong()).isEqualTo(4_294_967_296L);
        assertThat(report.path("heap").path("belowAdvisoryThreshold").asBoolean()).isFalse();
        assertThat(codesIn(report))
                .as("ZERO diagnostics of any kind — the threshold is strictly <, so exactly 4 GiB does "
                        + "not warn")
                .isEmpty();
    }

    /**
     * Cells (iv) and (vii) — the only host-independent way to prove ER read the launch correctly on a
     * machine whose absolute heap nobody knows. The reading is asserted as a PARSED NUMBER, and the ratio
     * replaces the earlier untolerance "value ~ 50% of the host limit", which could not fail.
     */
    @Test
    void thePercentageCellsReadTheValueAndOriginAndTheirHeapsAreInRatio() throws Exception {
        JsonNode fifty = cell("iv", List.of("-XX:MaxRAMPercentage=50"));
        JsonNode twentyFive = cell("vii", List.of("-XX:MaxRAMPercentage=25"));

        JsonNode fiftyPercent = fifty.path("heap").path("maxRamPercentage");
        assertThat(fiftyPercent.path("state").asText()).isEqualTo("PRESENT");
        assertThat(Double.parseDouble(fiftyPercent.path("value").asText())).isEqualTo(50.0d);
        assertThat(fiftyPercent.path("origin").asText()).isEqualTo("VM_CREATION");
        assertThat(fifty.path("heap").path("origin").asText()).isEqualTo("ERGONOMIC");

        JsonNode quarter = twentyFive.path("heap").path("maxRamPercentage");
        assertThat(Double.parseDouble(quarter.path("value").asText())).isEqualTo(25.0d);
        assertThat(quarter.path("origin").asText())
                .as("cell (vii): =25 and unset return the IDENTICAL value and differ ONLY in origin")
                .isEqualTo("VM_CREATION");

        double ratio = (double) fifty.path("heap").path("maxHeapBytes").asLong()
                / twentyFive.path("heap").path("maxHeapBytes").asLong();
        assertThat(ratio)
                .as("heap alignment moves the endpoints by kilobytes, not by 5%%")
                .isBetween(1.9d, 2.1d);

        for (JsonNode report : List.of(fifty, twentyFive)) {
            for (JsonNode diagnostic : report.path("diagnostics")) {
                assertThat(diagnostic.path("code").asText())
                        .as("FR-023 / FR-009: MaxRAMPercentage is recorded, never counted")
                        .isNotEqualTo("er.jvm.max-ram-percentage");
                assertThat(diagnostic.path("message").asText()).doesNotContain("MaxRAMPercentage");
            }
        }
    }

    /**
     * M2.1's eighth launch — the ONLY arm that crosses {@code EffectiveRetrievalMain.main}, where a
     * returned code becomes the process's exit status. A delegator that drops the return value greens
     * every in-process SC-008 arm while the shipped launch under the opt-in still exits {@code 0}.
     */
    @Test
    void theOptInFailsTheShippedCliLaunchAndOnlyWhenItIsSet() throws Exception {
        SubprocessRunner.Result strict = SubprocessRunner.run(SubprocessRunner.resolveJavaLauncher(),
                SubprocessRunner.resolveShadedJar(targetDir()), List.of(),
                Map.of("ER_JVM_GATE", "strict"), emptyStdin(),
                Files.createDirectories(tmp.resolve("cwd-optin")),
                tmp.resolve("optin.out"), tmp.resolve("optin.err"), "diagnostics");
        SubprocessRunner.Result cleared = diagnosticArm(List.of(), "optin-cleared");

        assertThat(strict.exitCode())
                .as("M2.1: ER_JVM_GATE=strict on cell (i)'s flag state exits 3")
                .isEqualTo(3);
        assertThat(cleared.exitCode())
                .as("and the same launch with the variable cleared exits 0 — `diagnostics` returns OK on "
                        + "its own, so the 0 proves the dispatch succeeded and the 3 is the gate's")
                .isZero();
        assertThat(codesIn(strict.stderr())).isEqualTo(codesIn(cleared.stderr()));
        assertThat(strict.stderr())
                .as("CLI's remedy text names index.sh / JAVA_OPTS, not the MCP config (sabotage x)")
                .contains("./index.sh").doesNotContain("MCP client config");
    }
}
