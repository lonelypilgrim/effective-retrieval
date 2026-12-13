package io.effective.retrieval.tests.trace;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 370 (FR-001, FR-023, research D1): where the capture point may and may not live.
 *
 * <p>Two invariants, both asserted against compiled classes rather than argued in review, because
 * both fail silently if they are ever broken:
 *
 * <ol>
 *   <li><strong>Capture sits ABOVE the shared service layer.</strong> {@code McpToolGateway} and
 *       {@code McpRetrievalFacade} are shared with the CLI. A capture point there would record
 *       command-line invocations as if they were agent calls, poisoning all four counts with
 *       non-agent traffic -- and nothing about the resulting numbers would look wrong.</li>
 *   <li><strong>Nothing on the fact path reads a record.</strong> A trace is evidence about agent
 *       behaviour, never about the indexed program (FR-023).</li>
 * </ol>
 *
 * <p>Class bytes are read through the classloader rather than the filesystem, because in this
 * module the dependencies arrive as jars and a filesystem walk silently finds nothing -- which
 * would turn every assertion below into a pass that means nothing.
 */
class TraceLayeringTest {

    private static final String TRACE_PACKAGE = "io/effective/retrieval/mcp/trace/";
    private static final String RECORDER = TRACE_PACKAGE + "CallTraceRecorder";

    /** Constant pool of one class, read through the classloader so jars and directories both work. */
    private static String constantPool(Class<?> type) throws IOException {
        String resource = "/" + type.getName().replace('.', '/') + ".class";
        try (InputStream in = TraceLayeringTest.class.getResourceAsStream(resource)) {
            assertThat(in).as("class bytes not found for %s", type.getName()).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
        }
    }

    /** Every class in the artifact that contains {@code anchor}, as (name, constant pool) pairs. */
    private static List<String[]> classesBesideAnchor(Class<?> anchor, String packagePrefix)
            throws IOException {
        URL location = anchor.getProtectionDomain().getCodeSource().getLocation();
        List<String[]> found = new ArrayList<>();
        Path path;
        try {
            path = Path.of(URI.create(location.toString()));
        } catch (RuntimeException ex) {
            path = Path.of(location.getPath());
        }
        if (Files.isDirectory(path)) {
            try (var stream = Files.walk(path)) {
                for (Path file : stream.filter(p -> p.toString().endsWith(".class")).toList()) {
                    String name = path.relativize(file).toString();
                    if (name.startsWith(packagePrefix)) {
                        found.add(new String[] {name,
                                new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1)});
                    }
                }
            }
            return found;
        }
        try (JarFile jar = new JarFile(path.toFile())) {
            var entries = jar.entries();
            while (entries.hasMoreElements()) {
                JarEntry entry = entries.nextElement();
                if (!entry.getName().endsWith(".class") || !entry.getName().startsWith(packagePrefix)) {
                    continue;
                }
                try (InputStream in = jar.getInputStream(entry)) {
                    found.add(new String[] {entry.getName(),
                            new String(in.readAllBytes(), StandardCharsets.ISO_8859_1)});
                }
            }
        }
        return found;
    }

    @Test
    void theSharedGatewayAndFacadeDoNotReferenceTheRecorder() throws IOException {
        List<Class<?>> shared = List.of(
                io.effective.retrieval.mcp.McpToolGateway.class,
                io.effective.retrieval.mcp.McpRetrievalFacade.class);

        for (Class<?> type : shared) {
            assertThat(constantPool(type))
                    .as("%s is shared with the CLI; capturing there would trace CLI invocations "
                            + "as agent calls and poison every count", type.getSimpleName())
                    .doesNotContain(RECORDER);
        }
    }

    @Test
    void theCapturePointIsInTheServerEntryPointWhereItBelongs() throws IOException {
        // The positive half. Without it, the negative assertions above would also pass on a build
        // where capture had been deleted entirely.
        assertThat(constantPool(io.effective.retrieval.mcp.McpServerMain.class))
                .as("McpServerMain must own the capture point (research D1)")
                .contains(RECORDER);
    }

    /**
     * Feature 381 — REPLACEMENT COVER for the seam the plan wanted and this guard refuses.
     *
     * <p>381's plan pinned the census emission site to {@code McpToolGateway.statusOrNull()}, which
     * {@link #theSharedGatewayAndFacadeDoNotReferenceTheRecorder()} above forbids. Emission moved to
     * {@code McpServerMain.initializeResult}, the immediate CALLER of {@code statusOrNull} — whose
     * return value carries the attempt's own outcome exactly, so FR-003a holds without amending this
     * guard.
     *
     * <p>What that move gives up is coverage of a SECOND caller: emission inside the gateway would
     * have fired for any invocation of the supplier, while emission at one call site fires only for
     * that one. FR-003 defines the census moment as the server's <strong>first status-observation
     * attempt</strong>, so this asserts the premise that makes the two definitions the same.
     *
     * <p><strong>CALL SITES, not classes.</strong> The first version of this guard counted CLASSES
     * whose constant pool named {@code statusOrNull}, which the diff gate correctly refused as
     * weaker than the premise: a second call inside {@code McpServerMain} would have passed it while
     * FR-003's moment silently stopped being the first supplier invocation. This counts the calls.
     *
     * <p>Comments are stripped before matching, so a javadoc mention is not a call. String literals
     * containing {@code //} are stripped with them — accepted, because a false LOW count is
     * impossible from that (stripping can only remove candidate matches, and the assertion is an
     * equality against a positive number, so an over-strip fails rather than passes).
     */
    @Test
    void statusOrNullHasExactlyOneProductionCallSiteAndItIsTheCensusEmissionPoint() throws IOException {
        Path main = repoRoot().resolve("retrieval-mcp/src/main/java/io/effective/retrieval/mcp");
        Path gateway = main.resolve("McpToolGateway.java");
        Path server = main.resolve("McpServerMain.java");
        assertThat(gateway).exists();
        assertThat(server).exists();

        // `cachedStatusOrNull` does NOT contain `statusOrNull` -- the S is capitalised -- so no
        // exclusion is needed for it. Verified rather than assumed, because the diff gate asserted
        // the opposite and a guard built on a false premise is worse than no guard.
        //
        // This asserts THE PATTERN THIS GUARD USES against the string it must not match. The first
        // version compared two literals -- assertThat("cachedStatusOrNull").doesNotContain(
        // "statusOrNull") -- which is constant-true and cannot fail on any code change: it read as
        // a check and was not one. Widening CALL_PATTERN to (?i), or to a \w* prefix, would make
        // every cachedStatusOrNull site count as a supplier invocation and inflate both counts
        // below; that is now caught here rather than silently believed.
        assertThat(matches("gateway.cachedStatusOrNull();", CALL_PATTERN))
                .as("the call pattern must not match the CACHE accessor, or every count below is "
                        + "measuring a different method than FR-003 names")
                .isZero();

        int declarations = matches(source(gateway), CALL_PATTERN);
        assertThat(declarations)
                .as("the gateway declares it once and calls it never")
                .isEqualTo(1);

        int callsInServer = matches(source(server), CALL_PATTERN);
        assertThat(callsInServer)
                .as("FR-003's census moment is the FIRST status-observation attempt; a second call "
                        + "here makes 'the first attempt' and 'the census's attempt' different "
                        + "things, and the moment must be re-decided rather than drift")
                .isEqualTo(1);

        Path root = repoRoot();
        List<String> otherCallers = new ArrayList<>();
        int scanned = 0;
        try (var stream = Files.walk(root)) {
            for (Path file : stream.filter(f -> f.toString().endsWith(".java"))
                    .filter(f -> f.toString().contains("/src/main/java/"))
                    .filter(f -> !insideDotDirectory(root.relativize(f)))
                    .filter(f -> !f.equals(gateway) && !f.equals(server))
                    .toList()) {
                scanned++;
                if (matches(source(file), CALL_PATTERN) > 0) {
                    otherCallers.add(root.relativize(file).toString());
                }
            }
        }
        assertThat(scanned)
                .as("the walk must have read this checkout's production sources, or the empty "
                        + "caller list below certifies nothing")
                .isPositive();
        assertThat(otherCallers)
                .as("no other production class may invoke the status supplier")
                .isEmpty();
    }

    /**
     * The walk above starts at the repository root, and a dot-directory there is never this
     * checkout's reactor: {@code .claude/worktrees/*} holds other sessions' git worktrees and
     * tracked snapshots, each with its own {@code McpServerMain}/{@code McpToolGateway} copy, so
     * without this the guard reported two "other callers" per worktree whenever it ran in a
     * checkout that had any.
     */
    private static boolean insideDotDirectory(Path relative) {
        for (Path segment : relative) {
            if (segment.toString().startsWith(".")) {
                return true;
            }
        }
        return false;
    }

    @Test
    void theCallerWalkSkipsDotDirectoriesButNotReactorModules() {
        assertThat(insideDotDirectory(Path.of(".claude/worktrees/x/retrieval-mcp/src/main/java/"
                + "io/effective/retrieval/mcp/McpServerMain.java"))).isTrue();
        assertThat(insideDotDirectory(Path.of("retrieval-mcp/src/main/java/io/effective/retrieval/"
                + "mcp/trace/TraceCensus.java"))).isFalse();
    }

    /** Source with comments removed, so a javadoc mention of a method is not a call to it. */
    private static String source(Path file) throws IOException {
        return Files.readString(file, StandardCharsets.UTF_8)
                .replaceAll("(?s)/\\*.*?\\*/", " ")
                .replaceAll("(?m)//.*$", " ");
    }

    /**
     * The one definition of "a call to {@code statusOrNull}", used by every count in the guard above
     * AND by the negative control that pins it off {@code cachedStatusOrNull}. Kept as a constant so
     * the control and the counts cannot drift apart -- a control that tested a different pattern
     * from the one in use would certify nothing.
     */
    private static final String CALL_PATTERN = "statusOrNull\\s*\\(";

    private static int matches(String text, String regex) {
        java.util.regex.Matcher matcher = java.util.regex.Pattern.compile(regex).matcher(text);
        int found = 0;
        while (matcher.find()) {
            found++;
        }
        return found;
    }

    private static Path repoRoot() {
        Path current = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
        return current.endsWith("retrieval-tests") ? current.getParent() : current;
    }

    @Test
    void noCoreRuntimeClassReferencesTheTracePackage() throws IOException {
        List<String[]> classes = classesBesideAnchor(
                io.effective.retrieval.core.runtime.output.ResponseJson.class,
                "io/effective/retrieval/core/");

        assertThat(classes)
                .as("the scan must have read real fact-path classes, or it certifies nothing")
                .isNotEmpty();
        List<String> offenders = classes.stream()
                .filter(pair -> pair[1].contains(TRACE_PACKAGE))
                .map(pair -> pair[0])
                .toList();
        assertThat(offenders)
                .as("a fact-path class referenced the trace package; a record is evidence about "
                        + "agent behaviour, never about the indexed program (FR-023)")
                .isEmpty();
    }

    @Test
    void noCoreApiClassReferencesTheTracePackage() throws IOException {
        List<String[]> classes = classesBesideAnchor(
                io.effective.retrieval.core.api.model.PluginToolDescriptor.class,
                "io/effective/retrieval/core/api/");

        assertThat(classes).isNotEmpty();
        assertThat(classes.stream().filter(pair -> pair[1].contains(TRACE_PACKAGE)).map(pair -> pair[0]))
                .isEmpty();
    }

    @Test
    void theCliReadsRecordsButNeverWritesOne() throws IOException {
        List<String[]> classes = classesBesideAnchor(
                io.effective.retrieval.cli.JavaRetrievalCli.class, "io/effective/retrieval/cli/");

        assertThat(classes).isNotEmpty();
        List<String> referencing = classes.stream()
                .filter(pair -> pair[1].contains(TRACE_PACKAGE))
                .map(pair -> pair[0])
                .toList();
        assertThat(referencing)
                .as("the CLI must reach the trace package for the summariser")
                .isNotEmpty();

        List<String> writers = classes.stream()
                .filter(pair -> pair[1].contains(RECORDER))
                .map(pair -> pair[0])
                .toList();
        assertThat(writers)
                .as("no CLI class may construct a recorder; command-line invocations are not traced")
                .isEmpty();
    }

    @Test
    void theDetectorWouldFireOnARealReference() throws IOException {
        // Negative control: this test class itself names the trace package in its constants, so a
        // detector that could not see anything would fail here rather than certify silence.
        assertThat(constantPool(TraceLayeringTest.class)).contains(TRACE_PACKAGE);
    }
}
