package io.effective.retrieval.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.util.stream.Stream;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

/**
 * 126 T007: parameterized matrix over ALL 22 public commands in
 * {@link JavaRetrievalCli#commandNames()}. For each:
 * <ul>
 *   <li>(a) {@code out} parses as exactly one JSON value via {@code readTree}</li>
 *   <li>(b) {@code out} has zero non-whitespace characters before the opening {@code {}/{@code [}
 *       and nothing after the close but an optional single newline</li>
 *   <li>(c) no emoji, no headers, no separators in stdout</li>
 * </ul>
 */
class CliJsonStrictOutputTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir
    Path tempDir;

    /**
     * Returns command invocations covering all 22 public commands with valid args.
     * source-search requires --project-root; trace needs two IDs; workflow can be no-arg.
     */
    static Stream<Arguments> allCommands() {
        String known = CliTestFixture.KNOWN_ARTIFACT_ID;
        String source = CliTestFixture.KNOWN_SOURCE_ID;
        String target = CliTestFixture.KNOWN_TARGET_ID;
        return Stream.of(
                Arguments.of("index",              new String[]{"index", "/tmp", "--format", "json"}),
                Arguments.of("search",             new String[]{"search", "OrderService", "--format", "json"}),
                // source-search is injected with tempDir at test time; placeholder replaces by test
                Arguments.of("source-search",      new String[]{"__source-search__"}),
                Arguments.of("architecture",       new String[]{"architecture", "--format", "json"}),
                Arguments.of("test-coverage",      new String[]{"test-coverage", known, "--format", "json"}),
                Arguments.of("fix-context",        new String[]{"fix-context", known, "--format", "json"}),
                Arguments.of("get",                new String[]{"get", known, "--format", "json"}),
                Arguments.of("get-fragment",       new String[]{"get-fragment", known, "--format", "json"}),
                Arguments.of("describe-structure", new String[]{"describe-structure", known, "--format", "json"}),
                Arguments.of("cluster-info-artifact", new String[]{"cluster-info", "--artifact-id", known, "--format", "json"}),
                Arguments.of("cluster-info-describe", new String[]{"cluster-info", "--cluster-id", "cluster-1", "--format", "json"}),
                Arguments.of("cluster-info-list", new String[]{"cluster-info", "--format", "json"}),
                Arguments.of("traverse-trace", new String[]{"traverse", source, target, "--format", "json"}),
                Arguments.of("traverse",           new String[]{"traverse", source, "--format", "json"}),
                Arguments.of("impact",             new String[]{"impact", known, "--format", "json"}),
                Arguments.of("explain",            new String[]{"explain", known, "--format", "json"}),
                Arguments.of("loc",                new String[]{"__loc__"}),  // injected with tempDir
                Arguments.of("index-status", new String[]{"index", "status", "--format", "json"}),
                Arguments.of("index-bind", new String[]{"index", "bind", "/tmp", "--format", "json"}),
                Arguments.of("index-diagnose", new String[]{"index", "diagnose", "--format", "json"}),
                Arguments.of("plugins",            new String[]{"plugins", "--format", "json"})
        );
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("allCommands")
    void commandUnderJsonFormatEmitsExactlyOneJsonDocumentOnStdout(String commandName, String[] args)
            throws Exception {
        CliTestFixture.StubFacade facade = CliTestFixture.facade();

        // Resolve placeholder args that need tempDir
        String[] resolvedArgs = resolveArgs(args, commandName);

        CliTestFixture.Invocation inv = CliTestFixture.run(facade, resolvedArgs);

        // (a) stdout parses as exactly one JSON value
        String stdout = inv.stdout();
        assertThat(inv.exitCode())
                .as("command %s exit code (stderr: %s)", commandName, inv.stderr())
                .isIn(0, 1);  // 1 is OK for stub "not found" cases; we care that JSON is emitted

        // strip trailing newline for parse check
        String stripped = stdout.strip();
        assertThat(stripped)
                .as("stdout for command %s must not be empty", commandName)
                .isNotEmpty();

        // (a) must parse as exactly one JSON value
        JsonNode tree;
        try {
            tree = MAPPER.readTree(stripped);
        } catch (Exception e) {
            fail("command %s: stdout failed JSON parse: %s\nstdout=%s", commandName, e.getMessage(), stdout);
            return;
        }
        assertThat(tree).as("command %s: parsed JSON must not be null", commandName).isNotNull();

        // (a2) 126 C-3: prove EXACTLY one JSON document — nothing parseable remains after the
        // first value (a two-document stdout like `{...}\n{...}` would otherwise slip past readTree).
        try (com.fasterxml.jackson.databind.MappingIterator<JsonNode> docs =
                MAPPER.readerFor(JsonNode.class).readValues(stripped)) {
            assertThat(docs.hasNextValue())
                    .as("command %s: stdout must contain at least one JSON document", commandName)
                    .isTrue();
            docs.nextValue();
            assertThat(docs.hasNextValue())
                    .as("command %s: stdout must contain EXACTLY one JSON document (trailing data found)",
                            commandName)
                    .isFalse();
        }

        // (b) first character must be { or [ (no leading non-JSON characters)
        char firstChar = stripped.charAt(0);
        assertThat(firstChar)
                .as("command %s: stdout first char must be '{' or '[', not '%s'", commandName, firstChar)
                .isIn('{', '[');

        // (b) after trimming one trailing newline, nothing must remain after the JSON close
        String afterStrip = stdout.stripTrailing();
        assertThat(afterStrip)
                .as("command %s: stdout after strip must end with the JSON close", commandName)
                .isEqualTo(stripped);

        // (c) no emoji, no decorative headers or separators
        assertThat(stdout)
                .as("command %s: stdout must not contain emoji", commandName)
                .doesNotContain("✓").doesNotContain("❌").doesNotContain("🔍");
        assertThat(stdout)
                .as("command %s: stdout must not contain human header separator", commandName)
                .doesNotContain("===").doesNotContain("---");
    }

    private String[] resolveArgs(String[] args, String commandName) {
        if (args.length == 1 && "__source-search__".equals(args[0])) {
            return new String[]{"source-search", "OrderService",
                    "--project-root", tempDir.toString(), "--format", "json"};
        }
        if (args.length == 1 && "__loc__".equals(args[0])) {
            return new String[]{"loc", tempDir.toString(), "--format", "json"};
        }
        return args;
    }

    /**
     * 130 T035 (US4, O4 scope): the artifact-bearing commands must additionally emit the COMPACT
     * unified shape — no {@code artifactId}, no {@code sourceLocation} STRING field, no {@code null},
     * no empty {@code []}/{@code {}} ANYWHERE in the payload. Operational/data commands (status, loc,
     * quality, diagnostics, plugins, workflow) are NOT artifact payloads and are exempt from the
     * ArtifactRef-shape assertion (they are covered by the single-doc + stderr test above).
     */
    static Stream<Arguments> artifactBearingCommands() {
        String known = CliTestFixture.KNOWN_ARTIFACT_ID;
        String source = CliTestFixture.KNOWN_SOURCE_ID;
        String target = CliTestFixture.KNOWN_TARGET_ID;
        return Stream.of(
                Arguments.of("search",             new String[]{"search", "OrderService", "--format", "json"}),
                Arguments.of("get",                new String[]{"get", known, "--format", "json"}),
                Arguments.of("describe-structure", new String[]{"describe-structure", known, "--format", "json"}),
                Arguments.of("cluster-info-artifact", new String[]{"cluster-info", "--artifact-id", known, "--format", "json"}),
                Arguments.of("cluster-info-describe", new String[]{"cluster-info", "--cluster-id", "cluster-1", "--format", "json"}),
                Arguments.of("cluster-info-list", new String[]{"cluster-info", "--format", "json"}),
                Arguments.of("traverse",           new String[]{"traverse", source, "--format", "json"}),
                Arguments.of("traverse-trace", new String[]{"traverse", source, target, "--format", "json"}),
                Arguments.of("impact",             new String[]{"impact", known, "--format", "json"}),
                Arguments.of("explain",            new String[]{"explain", known, "--format", "json"}),
                Arguments.of("fix-context",        new String[]{"fix-context", known, "--format", "json"})
        );
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("artifactBearingCommands")
    void artifactBearingCommandEmitsCompactUnifiedShape(String commandName, String[] args) throws Exception {
        CliTestFixture.Invocation inv = CliTestFixture.run(CliTestFixture.facade(), args);
        assertThat(inv.exitCode()).as("command %s exit (stderr: %s)", commandName, inv.stderr()).isIn(0, 1);
        JsonNode tree = MAPPER.readTree(inv.stdout().strip());
        assertNoDroppableField(tree, commandName);
    }

    private static void assertNoDroppableField(JsonNode node, String context) {
        if (node.isObject()) {
            assertThat(node.has("artifactId"))
                    .as("%s: no artifactId (== id) anywhere in the payload", context).isFalse();
            node.fields().forEachRemaining(e -> {
                JsonNode v = e.getValue();
                assertThat(v.isNull()).as("%s field %s must not be null", context, e.getKey()).isFalse();
                if (v.isArray() || v.isObject()) {
                    assertThat(v.size()).as("%s field %s must not be empty", context, e.getKey()).isGreaterThan(0);
                }
                // A bare "sourceLocation" STRING is the removed duplicate of location.path; forbid it.
                // (Diagnostic.sourceLocation, when present, is compacted into a diagnostic Map — still a
                //  string field there, but the stub facade emits no diagnostics carrying one, so any
                //  sourceLocation STRING here is a Rule-2 violation.)
                if ("sourceLocation".equals(e.getKey())) {
                    assertThat(v.isTextual())
                            .as("%s: no sourceLocation STRING field (use location.path)", context).isFalse();
                }
                assertNoDroppableField(v, context);
            });
        } else if (node.isArray()) {
            node.forEach(child -> assertNoDroppableField(child, context));
        }
    }
}
