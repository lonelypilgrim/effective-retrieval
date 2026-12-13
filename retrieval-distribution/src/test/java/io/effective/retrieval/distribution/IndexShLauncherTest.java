package io.effective.retrieval.distribution;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 368 — the launcher (path b), verified by REAL EXECUTION of a copy of {@code index.sh}.
 *
 * <p>{@code index.sh:32} is {@code set -euo pipefail} and macOS ships bash 3.2. {@code bash -n} catches
 * NONE of the four hazards this class exists to fail on: a bare acceptance probe aborting the script on
 * exactly the older JDK the probe protects (L0/L4), a bare {@code ${JAVA_TOOL_OPTIONS}} aborting under
 * {@code set -u} for almost every operator (L5), a bare {@code LISTING="$(…)"} aborting when the listing
 * launch fails (L3), and {@code "${arr[@]}"} on an empty array aborting under {@code set -u} (L7). So the
 * script is EXECUTED here, never linted.
 *
 * <p>The stub {@code java} (written by {@link #stubJava}) is the instrument: it emits a CONFIGURABLE
 * {@code -XX:+PrintFlagsFinal -version} listing so a flag can be made absent, default-{@code false} or
 * default-{@code true}; it exits NON-ZERO when its argv carries a named candidate flag, so FR-013's omit
 * branch is reachable; and it records BOTH its argv and its environment, because a real JVM consumes
 * {@code JAVA_TOOL_OPTIONS} itself and the test must be able to tell a DETECTED operator term from an
 * INHERITED one (TQ-008). The stub script counts on neither side of the LOC budget; this driver counts
 * as numerator.
 */
class IndexShLauncherTest {

    private static final String COMPACT = "-XX:+UseCompactObjectHeaders";
    private static final String DEDUP = "-XX:+UseStringDeduplication";
    private static final String PERCENT = "-XX:MaxRAMPercentage=50";
    private static final String NATIVE_ACCESS = "--enable-native-access=ALL-UNNAMED";
    private static final List<String> CANONICAL = List.of(COMPACT, DEDUP, PERCENT);

    /** One {@code -XX:+PrintFlagsFinal} listing shape, per FR-013's measured form. */
    private record FlagShape(boolean present, boolean value) {
        static final FlagShape ABSENT = new FlagShape(false, false);
        static final FlagShape PRESENT_FALSE = new FlagShape(true, false);
        static final FlagShape PRESENT_TRUE = new FlagShape(true, true);
    }

    /** What one executed launch produced. */
    private record Launch(int exitCode, String stdout, String stderr, List<List<String>> recordedArgv) {
        /** The exec'd argv — the one carrying {@code -jar}. Never a probe launch. */
        List<String> execArgv() {
            for (List<String> argv : recordedArgv) {
                if (argv.contains("-jar")) {
                    return argv;
                }
            }
            throw new AssertionError("index.sh never reached exec: no recorded argv carried -jar. "
                    + "Recorded launches: " + recordedArgv + "\n--- stderr ---\n" + stderr);
        }

        /** The single stderr line FR-014/L8 requires, in its pinned closed-vocabulary format. */
        String launcherLine() {
            for (String line : stderr.split("\\R")) {
                if (line.startsWith("er.jvm.launcher:")) {
                    return line;
                }
            }
            throw new AssertionError("no `er.jvm.launcher:` line on stderr (FR-014, L8). stderr was:\n" + stderr);
        }
    }

    @TempDir
    Path tmp;

    private Path stubDir;

    /**
     * Writes the configurable stub {@code java}. Invocation kinds it distinguishes:
     * the L3 listing launch ({@code -XX:+PrintFlagsFinal}), an L4 acceptance probe (a bare
     * {@code <flag> -version}), and the final exec (carries {@code -jar}).
     */
    private void stubJava(Map<String, FlagShape> listing, List<String> rejected) throws IOException {
        stubDir = Files.createDirectories(tmp.resolve("stubbin"));
        // Re-installing the instrument RESETS its recording. @TempDir is per test METHOD, so without
        // this the launch counter and the argv-N files survive into the next stubJava of a loop or a
        // two-run case, and execArgv() returns the FIRST run's argv for every later run — the cells
        // after the first would then assert against a launch they did not make.
        try (var recorded = Files.list(stubDir)) {
            for (Path file : recorded.toList()) {
                String name = file.getFileName().toString();
                if (name.equals("count") || name.startsWith("argv-") || name.startsWith("env-")) {
                    Files.delete(file);
                }
            }
        }
        StringBuilder flags = new StringBuilder();
        listing.forEach((name, shape) -> {
            if (shape.present()) {
                flags.append("     bool ").append(name).append(" = ").append(shape.value())
                        .append("  {product} {default}\n");
            }
        });
        Files.writeString(stubDir.resolve("listing"), flags.toString(), StandardCharsets.UTF_8);
        Files.writeString(stubDir.resolve("rejected"), String.join("\n", rejected) + "\n", StandardCharsets.UTF_8);
        Path java = stubDir.resolve("java");
        Files.writeString(java, """
                #!/usr/bin/env bash
                D="$(cd "$(dirname "$0")" && pwd)"
                n=0
                if [ -f "$D/count" ]; then n=$(cat "$D/count"); fi
                n=$((n + 1)); echo "$n" > "$D/count"
                : > "$D/argv-$n"
                for a in "$@"; do echo "$a" >> "$D/argv-$n"; done
                env > "$D/env-$n"
                case " $* " in
                    *" -XX:+PrintFlagsFinal "*) cat "$D/listing"; exit 0 ;;
                    *" -jar "*) exit 0 ;;
                esac
                while read -r r; do
                    if [ -n "$r" ]; then
                        case " $* " in *" $r "*) exit 1 ;; esac
                    fi
                done < "$D/rejected"
                exit 0
                """, StandardCharsets.UTF_8);
        java.toFile().setExecutable(true);
    }

    /** Runs a COPY of index.sh, with a dummy jar already in place (D3) so it never spawns ./mvnw. */
    private Launch runLauncher(Map<String, String> env, String... args) throws IOException, InterruptedException {
        Path repo = Files.createDirectories(tmp.resolve("repo"));
        Path script = repo.resolve("index.sh");
        Files.copy(DistributionTestRepository.repoRoot().resolve("index.sh"), script,
                StandardCopyOption.REPLACE_EXISTING);
        Path jarDir = Files.createDirectories(repo.resolve("retrieval-distribution/target"));
        Files.writeString(jarDir.resolve("retrieval-distribution-0.1.0-SNAPSHOT.jar"), "not a real jar");
        Path project = Files.createDirectories(tmp.resolve("project"));

        List<String> command = new ArrayList<>(List.of("bash", script.toString(), project.toString()));
        command.addAll(List.of(args));
        ProcessBuilder pb = new ProcessBuilder(command);
        pb.directory(repo.toFile());
        Map<String, String> childEnv = pb.environment();
        childEnv.remove("JAVA_OPTS");
        childEnv.remove("JAVA_TOOL_OPTIONS");
        childEnv.put("PATH", stubDir + ":/usr/bin:/bin");
        childEnv.putAll(env);
        Path out = tmp.resolve("launcher.out");
        Path err = tmp.resolve("launcher.err");
        pb.redirectOutput(out.toFile());
        pb.redirectError(err.toFile());
        Process process = pb.start();
        if (!process.waitFor(60, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new AssertionError("index.sh did not exit within 60s");
        }
        List<List<String>> argvs = new ArrayList<>();
        int launches = Files.exists(stubDir.resolve("count"))
                ? Integer.parseInt(Files.readString(stubDir.resolve("count")).trim()) : 0;
        for (int i = 1; i <= launches; i++) {
            argvs.add(Files.readAllLines(stubDir.resolve("argv-" + i), StandardCharsets.UTF_8));
        }
        return new Launch(process.exitValue(), Files.readString(out, StandardCharsets.UTF_8),
                Files.readString(err, StandardCharsets.UTF_8), argvs);
    }

    private Map<String, FlagShape> bothPresentAndOff() {
        Map<String, FlagShape> listing = new LinkedHashMap<>();
        listing.put("UseCompactObjectHeaders", FlagShape.PRESENT_FALSE);
        listing.put("UseStringDeduplication", FlagShape.PRESENT_FALSE);
        return listing;
    }

    /** The ER-policy terms in the argv, in argv order — never the whole argv. */
    private static List<String> policyTerms(List<String> argv) {
        List<String> found = new ArrayList<>();
        argv.forEach(token -> {
            if (CANONICAL.contains(token)) {
                found.add(token);
            }
        });
        return found;
    }

    private static void assertAllBeforeJar(List<String> argv) {
        int jar = argv.indexOf("-jar");
        assertThat(jar).as("the exec'd argv must carry -jar").isNotNegative();
        for (String term : policyTerms(argv)) {
            assertThat(argv.indexOf(term))
                    .as("%s must sit BEFORE -jar; after it, it is a program argument and not a JVM option", term)
                    .isLessThan(jar);
        }
    }

    // ---------------------------------------------------------------- SC-001 / US1-1 / FR-022

    @Test
    void indexBranchCarriesTheCanonicalPolicyExactlyOnceEachBeforeJar() throws Exception {
        stubJava(bothPresentAndOff(), List.of());
        Launch launch = runLauncher(Map.of(), "index");
        List<String> argv = launch.execArgv();

        assertThat(policyTerms(argv))
                .as("SC-001 / FR-022: the ER-contributed options as an ORDERED list, each exactly once")
                .containsExactlyElementsOf(CANONICAL);
        assertThat(argv).as("FR-012: the pre-existing default survives").contains(NATIVE_ACCESS);
        assertAllBeforeJar(argv);
        assertThat(argv.subList(argv.indexOf("-jar"), argv.size()))
                .as("the index branch passes the project root positionally")
                .containsSubsequence("-jar", "index");
    }

    /** US1-5 / L1 — one policy, BOTH exec branches. A read command must not stay on the old default. */
    @Test
    void readBranchCarriesTheIdenticalOptionSet() throws Exception {
        stubJava(bothPresentAndOff(), List.of());
        Launch indexRun = runLauncher(Map.of(), "index");
        List<String> indexTerms = policyTerms(indexRun.execArgv());
        stubJava(bothPresentAndOff(), List.of());
        Launch readRun = runLauncher(Map.of(), "status");

        assertThat(indexTerms)
                .as("L1 is only a real check if the shared set is the POLICY. Two empty sets are also "
                        + "identical, and a launcher that contributes nothing to either branch would pass "
                        + "an equality-only assertion while satisfying no requirement at all")
                .containsExactlyElementsOf(CANONICAL);
        assertThat(policyTerms(readRun.execArgv()))
                .as("L1: the read branch (index.sh:68) gets the identical option set as the index branch")
                .containsExactlyElementsOf(indexTerms);
        assertAllBeforeJar(readRun.execArgv());
    }

    /** SC-001's FR-012 half — a NON-heap JAVA_OPTS, so L5 does not short-circuit the question. */
    @Test
    void operatorJavaOptsIsAddedToNeverReplaced() throws Exception {
        stubJava(bothPresentAndOff(), List.of());
        Launch launch = runLauncher(Map.of("JAVA_OPTS", "-Dfoo=bar"), "index");
        List<String> argv = launch.execArgv();

        assertThat(argv).as("FR-012: the operator's own term survives").contains("-Dfoo=bar");
        assertThat(argv)
                .as("FR-012: and so does --enable-native-access, which index.sh:37 REPLACES today "
                        + "whenever JAVA_OPTS is set — the flag whose absence produces the Lucene startup "
                        + "warnings the guide exists to avoid")
                .contains(NATIVE_ACCESS);
        assertThat(policyTerms(argv))
                .as("FR-022: and all three policy terms, still in canonical order")
                .containsExactlyElementsOf(CANONICAL);
        assertAllBeforeJar(argv);
    }

    // ---------------------------------------------------------------- SC-002, seven cases, both variables

    @Test
    void operatorHeapTermInJavaOptsSuppressesThePercentage() throws Exception {
        for (String operatorTerm : List.of("-Xmx3g", "-XX:MaxRAMPercentage=80", "-XX:MaxRAM=2g",
                "-XX:MaxRAMFraction=2", "-Xms1g -Xmx6g")) {
            stubJava(bothPresentAndOff(), List.of());
            List<String> argv = runLauncher(Map.of("JAVA_OPTS", operatorTerm), "index").execArgv();

            assertThat(policyTerms(argv))
                    .as("SC-002 (JAVA_OPTS=%s): ZERO ER-added heap terms, both closer flags kept", operatorTerm)
                    .containsExactly(COMPACT, DEDUP);
            assertThat(argv)
                    .as("SC-002 (JAVA_OPTS=%s): the operator's own terms reach the JVM", operatorTerm)
                    .containsAll(List.of(operatorTerm.split(" ")));
        }
    }

    /**
     * SC-002's second arm and US1-7 — sabotage (ix) must fail HERE and nowhere else. A launcher reading
     * {@code JAVA_OPTS} alone passes every other criterion in this feature and then appends
     * {@code -XX:MaxRAMPercentage=50} on top of an operator's escape-hatch {@code -Xmx}, where the command
     * line typically beats {@code JAVA_TOOL_OPTIONS} — a silent, total override.
     */
    @Test
    void operatorHeapTermInJavaToolOptionsAlsoSuppressesThePercentage() throws Exception {
        for (String operatorTerm : List.of("-Xmx3g", "-XX:MaxRAMPercentage=80")) {
            stubJava(bothPresentAndOff(), List.of());
            List<String> argv = runLauncher(
                    Map.of("JAVA_TOOL_OPTIONS", operatorTerm, "JAVA_OPTS", ""), "index").execArgv();

            assertThat(policyTerms(argv))
                    .as("SC-002 (JAVA_TOOL_OPTIONS=%s, JAVA_OPTS empty): ZERO ER-added heap terms, both "
                            + "closer flags kept in canonical order", operatorTerm)
                    .containsExactly(COMPACT, DEDUP);
        }
    }

    // ---------------------------------------------------------------- SC-009, seven shapes

    @Test
    void aFlagAbsentFromTheListingIsNeverPassed() throws Exception {
        Map<String, FlagShape> listing = new LinkedHashMap<>();
        listing.put("UseCompactObjectHeaders", FlagShape.ABSENT);
        listing.put("UseStringDeduplication", FlagShape.PRESENT_FALSE);
        stubJava(listing, List.of());
        List<String> argv = runLauncher(Map.of(), "index").execArgv();

        assertThat(policyTerms(argv))
                .as("SC-009 pre-JEP-519 JDK: an absent flag is omitted; the other two survive")
                .containsExactly(DEDUP, PERCENT);
    }

    /** SC-009's JDK-27 pair — the criterion's whole point: JEP 534 defaults ONE of the two flags on. */
    @Test
    void aFlagAlreadyTrueIsOmittedWhileTheOtherIsStillPassed() throws Exception {
        Map<String, FlagShape> listing = new LinkedHashMap<>();
        listing.put("UseCompactObjectHeaders", FlagShape.PRESENT_TRUE);
        listing.put("UseStringDeduplication", FlagShape.PRESENT_FALSE);
        stubJava(listing, List.of());
        List<String> argv = runLauncher(Map.of(), "index").execArgv();

        assertThat(policyTerms(argv))
                .as("SC-009 / US1-6: UseCompactObjectHeaders omitted as already satisfied, "
                        + "UseStringDeduplication STILL passed — dropping both abandons half the closer")
                .containsExactly(DEDUP, PERCENT);
        assertThat(argv).as("and it is not passed under any spelling").doesNotContain(COMPACT);
    }

    /**
     * SC-009's SEVENTH case and US1-4 — the {@code set -e} hazard, executed. An unguarded acceptance
     * probe kills {@code index.sh} outright here, on exactly the older JDK the probe exists to protect.
     */
    @Test
    void aRejectedFlagIsOmittedAndTheLauncherStillReachesExec() throws Exception {
        stubJava(bothPresentAndOff(), List.of(COMPACT));
        Launch launch = runLauncher(Map.of(), "index");
        List<String> argv = launch.execArgv();

        assertThat(argv)
                .as("US1-4: the rejected flag is absent — an unrecognised -XX: aborts JVM startup "
                        + "before main, so passing it is a total outage")
                .doesNotContain(COMPACT);
        assertThat(policyTerms(argv))
                .as("SC-009 case 7: the OTHER flag is still passed and the heap term still applies")
                .containsExactly(DEDUP, PERCENT);
        assertThat(launch.exitCode())
                .as("L0: and the script SURVIVED the non-zero probe under `set -euo pipefail` — "
                        + "a bare probe aborts here and never reaches exec")
                .isZero();
    }

    /** L3's fail-safe direction: a JVM that cannot list its flags contributes no closer flag. */
    @Test
    void anUnreadableListingOmitsEveryCandidateFlagAndStillExecs() throws Exception {
        stubJava(new LinkedHashMap<>(), List.of());
        Launch launch = runLauncher(Map.of(), "index");

        assertThat(policyTerms(launch.execArgv()))
                .as("L3: an empty listing treats every candidate as absent — the fail-safe direction (R-6)")
                .containsExactly(PERCENT);
        assertThat(launch.exitCode()).as("and the launcher still reaches exec").isZero();
    }

    // ---------------------------------------------------------------- L8, the pinned stderr line

    @Test
    void launcherReportsItsSelectionOnceInThePinnedFormat() throws Exception {
        stubJava(bothPresentAndOff(), List.of());
        Launch launch = runLauncher(Map.of(), "index");

        assertThat(launch.launcherLine())
                .as("L8 / FR-014: one line, closed vocabulary, so the assertion is exact and not a substring")
                .isEqualTo("er.jvm.launcher: opts=[" + String.join(" ", CANONICAL) + "] "
                        + "compact-object-headers=added string-deduplication=added "
                        + "heap=added:MaxRAMPercentage=50");
        assertThat(launch.stderr().split("er\\.jvm\\.launcher:", -1).length - 1)
                .as("FR-014: printed ONCE")
                .isEqualTo(1);
    }

    @Test
    void launcherLineNamesWhyEachFlagWasOmitted() throws Exception {
        Map<String, FlagShape> listing = new LinkedHashMap<>();
        listing.put("UseCompactObjectHeaders", FlagShape.PRESENT_TRUE);
        listing.put("UseStringDeduplication", FlagShape.ABSENT);
        stubJava(listing, List.of());
        Launch launch = runLauncher(Map.of(), "index");

        assertThat(launch.launcherLine())
                .as("L8: the two omission reasons are distinct values in the closed vocabulary")
                .isEqualTo("er.jvm.launcher: opts=[" + PERCENT + "] "
                        + "compact-object-headers=omitted:already-default string-deduplication=omitted:absent "
                        + "heap=added:MaxRAMPercentage=50");
    }

    /** L8's precedence rule: JAVA_OPTS wins the label when BOTH variables carry a heap term. */
    @Test
    void launcherLineNamesJavaOptsWhenBothVariablesCarryAHeapTerm() throws Exception {
        stubJava(bothPresentAndOff(), List.of());
        Launch launch = runLauncher(
                Map.of("JAVA_OPTS", "-Xmx3g", "JAVA_TOOL_OPTIONS", "-Xmx6g"), "index");

        assertThat(launch.launcherLine())
                .as("L8: JAVA_OPTS becomes command-line argv and typically beats JAVA_TOOL_OPTIONS, so it "
                        + "names the term that actually took effect")
                .isEqualTo("er.jvm.launcher: opts=[" + COMPACT + " " + DEDUP + "] "
                        + "compact-object-headers=added string-deduplication=added "
                        + "heap=omitted:operator-set:JAVA_OPTS");
    }

    @Test
    void launcherLineNamesJavaToolOptionsWhenOnlyItCarriesAHeapTerm() throws Exception {
        stubJava(bothPresentAndOff(), List.of());
        Launch launch = runLauncher(Map.of("JAVA_TOOL_OPTIONS", "-Xmx6g", "JAVA_OPTS", ""), "index");

        assertThat(launch.launcherLine())
                .as("L8: the other side of the precedence rule. Asserted as the WHOLE line, like its "
                        + "sibling above: the vocabulary is closed, so a substring match here would pass "
                        + "an implementation that also mislabelled a flag on the same line")
                .isEqualTo("er.jvm.launcher: opts=[" + COMPACT + " " + DEDUP + "] "
                        + "compact-object-headers=added string-deduplication=added "
                        + "heap=omitted:operator-set:JAVA_TOOL_OPTIONS");
    }

    /**
     * TQ-008 — the stub records its ENVIRONMENT as well as its argv, because a real JVM consumes
     * {@code JAVA_TOOL_OPTIONS} itself. Without this the test cannot tell a DETECTED operator term from
     * one merely inherited by the probe launches.
     */
    @Test
    void probeLaunchesInheritJavaToolOptionsSoDetectionMustBeExplicit() throws Exception {
        stubJava(bothPresentAndOff(), List.of());
        runLauncher(Map.of("JAVA_TOOL_OPTIONS", "-Xmx3g", "JAVA_OPTS", ""), "index");

        List<String> firstLaunch = Files.readAllLines(stubDir.resolve("argv-1"), StandardCharsets.UTF_8);
        assertThat(firstLaunch)
                .as("L3: the FIRST thing the launcher does is take one -XX:+PrintFlagsFinal listing of the "
                        + "binary it will exec — the decision is read from the listing, never from a parsed "
                        + "JDK version string")
                .contains("-XX:+PrintFlagsFinal");
        String probeEnv = Files.readString(stubDir.resolve("env-1"), StandardCharsets.UTF_8);
        assertThat(probeEnv)
                .as("TQ-008: and that probe launch INHERITS JAVA_TOOL_OPTIONS, exactly as a real JVM would. "
                        + "So the launcher's heap detection has to READ the variable; it can never observe "
                        + "an effect of it, and a test that could not tell those apart would certify "
                        + "sabotage (ix)")
                .contains("JAVA_TOOL_OPTIONS=-Xmx3g");
    }
}
