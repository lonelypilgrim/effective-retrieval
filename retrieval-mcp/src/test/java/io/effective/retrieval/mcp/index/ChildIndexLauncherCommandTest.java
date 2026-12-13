package io.effective.retrieval.mcp.index;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;

/**
 * Feature 532 (T005, plan D3, D10, FR-003, FR-003a, FR-014): the exact argument vector, environment and reported
 * heap, through the constructor seam. No process is started.
 */
class ChildIndexLauncherCommandTest {
    private static final long GIB = 1024L * 1024 * 1024;
    private static final Path ROOT = Path.of("/work/project");
    private static final String JOB = "index-job-123e4567-e89b-12d3-a456-426614174000";
    private static final String RESULT = "/work/project/.effective-retrieval/index-child/" + JOB + ".result.json";
    private static final Predicate<String> ALL_FLAGS_KNOWN = flag -> true;
    private static final List<String> SERVER_ARGS = List.of("-Der.parse.astCompaction=false",
            "--enable-native-access=ALL-UNNAMED", "--add-modules=jdk.incubator.vector",
            "-javaagent:/opt/agents/jacoco.jar=destfile=x", "-Xmx3g", "-XX:+UseG1GC");
    private static final List<String> FORWARDED = List.of("-Der.parse.astCompaction=false",
            "--enable-native-access=ALL-UNNAMED", "--add-modules=jdk.incubator.vector");

    @Test
    void noOperatorOptionsGetsThePercentageBothFlagsAndExitOnOutOfMemory() {
        ChildIndexLauncher.Command command = launcher(List.of(), ALL_FLAGS_KNOWN).command(ROOT, JOB, false);

        assertThat(command.argv()).containsExactlyElementsOf(argv(List.of("-XX:MaxRAMPercentage=50",
                "-XX:+UseCompactObjectHeaders", "-XX:+UseStringDeduplication", "-XX:+ExitOnOutOfMemoryError"),
                false));
        assertThat(command.childMaxHeap()).isEqualTo(new ChildMaxHeap(8 * GIB, "percentage:50"));
    }

    @Test
    void anOperatorXmxReplacesThePercentageAndIsReportedAsTheHeap() {
        ChildIndexLauncher.Command command = launcher(List.of("-Xmx2g"), ALL_FLAGS_KNOWN).command(ROOT, JOB, false);

        assertThat(command.argv()).containsExactlyElementsOf(argv(List.of("-XX:+UseCompactObjectHeaders",
                "-XX:+UseStringDeduplication", "-XX:+ExitOnOutOfMemoryError", "-Xmx2g"), false));
        assertThat(command.childMaxHeap()).isEqualTo(new ChildMaxHeap(2 * GIB, "operator"));
    }

    @Test
    void anOperatorMaxHeapSizeIsTheSameHeapTermAsXmx() {
        ChildIndexLauncher.Command command = launcher(List.of("-XX:MaxHeapSize=3g"), ALL_FLAGS_KNOWN)
                .command(ROOT, JOB, false);

        assertThat(command.argv()).containsExactlyElementsOf(argv(List.of("-XX:+UseCompactObjectHeaders",
                "-XX:+UseStringDeduplication", "-XX:+ExitOnOutOfMemoryError", "-XX:MaxHeapSize=3g"), false));
        assertThat(command.childMaxHeap()).isEqualTo(new ChildMaxHeap(3 * GIB, "operator"));
    }

    @Test
    void anOperatorMaxRamPercentageReplacesOurs() {
        ChildIndexLauncher.Command command = launcher(List.of("-XX:MaxRAMPercentage=30"), ALL_FLAGS_KNOWN)
                .command(ROOT, JOB, false);

        assertThat(command.argv()).doesNotContain("-XX:MaxRAMPercentage=50").contains("-XX:MaxRAMPercentage=30");
        assertThat(command.childMaxHeap()).isEqualTo(new ChildMaxHeap(16 * GIB * 30 / 100, "operator"));
    }

    @Test
    void anXmsAloneKeepsThePercentage() {
        ChildIndexLauncher.Command command = launcher(List.of("-Xms1g"), ALL_FLAGS_KNOWN).command(ROOT, JOB, false);

        assertThat(command.argv()).containsExactlyElementsOf(argv(List.of("-XX:MaxRAMPercentage=50",
                "-XX:+UseCompactObjectHeaders", "-XX:+UseStringDeduplication", "-XX:+ExitOnOutOfMemoryError",
                "-Xms1g"), false));
        assertThat(command.childMaxHeap()).isEqualTo(new ChildMaxHeap(8 * GIB, "percentage:50"));
    }

    @Test
    void anOperatorSettingForAFlagSuppressesOurs() {
        ChildIndexLauncher.Command command = launcher(List.of("-XX:-UseStringDeduplication"), ALL_FLAGS_KNOWN)
                .command(ROOT, JOB, false);

        assertThat(command.argv()).containsExactlyElementsOf(argv(List.of("-XX:MaxRAMPercentage=50",
                "-XX:+UseCompactObjectHeaders", "-XX:+ExitOnOutOfMemoryError", "-XX:-UseStringDeduplication"),
                false));
    }

    @Test
    void aFlagTheServerJvmDoesNotKnowIsOmitted() {
        ChildIndexLauncher.Command command = launcher(List.of(), flag -> !flag.equals("UseCompactObjectHeaders"))
                .command(ROOT, JOB, false);

        assertThat(command.argv()).containsExactlyElementsOf(argv(List.of("-XX:MaxRAMPercentage=50",
                "-XX:+UseStringDeduplication", "-XX:+ExitOnOutOfMemoryError"), false));
    }

    @Test
    void aForcedJobAppendsForceLast() {
        ChildIndexLauncher.Command command = launcher(List.of(), ALL_FLAGS_KNOWN).command(ROOT, JOB, true);

        assertThat(command.argv()).containsExactlyElementsOf(argv(List.of("-XX:MaxRAMPercentage=50",
                "-XX:+UseCompactObjectHeaders", "-XX:+UseStringDeduplication", "-XX:+ExitOnOutOfMemoryError"),
                true));
        assertThat(command.argv().subList(command.argv().size() - 7, command.argv().size()))
                .containsExactly("--project-root", "/work/project", "--job-id", JOB, "--result", RESULT, "--force");
    }

    @Test
    void theServersJavaOptionVariablesAreStrippedAndEverythingElseIsKept() {
        Map<String, String> env = Map.of("PATH", "/usr/bin", "HOME", "/home/u", "JAVA_TOOL_OPTIONS", "-Xmx3g",
                "JDK_JAVA_OPTIONS", "-Xmx3g", "_JAVA_OPTIONS", "-Xmx3g", "ER_INDEX_JAVA_OPTS", "-Xmx2g",
                "ER_MCP_TOOL_TIER", "advanced");

        ChildIndexLauncher.Command command = new ChildIndexLauncher(config(List.of()), ChildIndexLauncher.MAIN_CLASS,
                Path.of("/opt/jdk"), "/srv/er.jar", env, SERVER_ARGS, ALL_FLAGS_KNOWN, 16 * GIB)
                .command(ROOT, JOB, false);

        assertThat(command.environment()).isEqualTo(Map.of("PATH", "/usr/bin", "HOME", "/home/u",
                "ER_INDEX_JAVA_OPTS", "-Xmx2g", "ER_MCP_TOOL_TIER", "advanced"));
        assertThat(command.environment().keySet()).doesNotContainAnyElementsOf(
                Set.of("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS"));
    }

    @Test
    void childFilesLiveUnderTheWorkspace() {
        assertThat(ChildIndexLauncher.resultPath(ROOT, JOB)).isEqualTo(Path.of(RESULT));
        assertThat(ChildIndexLauncher.logPath(ROOT, JOB))
                .isEqualTo(Path.of("/work/project/.effective-retrieval/index-child/" + JOB + ".log"));
    }

    private static ChildIndexLauncher launcher(List<String> operatorOptions, Predicate<String> flags) {
        return new ChildIndexLauncher(config(operatorOptions), ChildIndexLauncher.MAIN_CLASS, Path.of("/opt/jdk"),
                "/srv/er.jar", Map.of("PATH", "/usr/bin"), SERVER_ARGS, flags, 16 * GIB);
    }

    private static IndexIsolationConfig config(List<String> operatorOptions) {
        return new IndexIsolationConfig(IndexExecution.CHILD, operatorOptions, 7200);
    }

    /** {@code java}, then {@code jvmOptions} (ER's then the operator's), the forwarded server args, the class. */
    private static List<String> argv(List<String> jvmOptions, boolean force) {
        List<String> argv = new ArrayList<>();
        argv.add("/opt/jdk/bin/java");
        argv.addAll(jvmOptions);
        argv.addAll(FORWARDED);
        argv.addAll(List.of("-cp", "/srv/er.jar", "io.effective.retrieval.mcp.index.IndexChildMain",
                "--project-root", "/work/project", "--job-id", JOB, "--result", RESULT));
        if (force) {
            argv.add("--force");
        }
        return argv;
    }
}
