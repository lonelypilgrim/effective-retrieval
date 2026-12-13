package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Real dispatch inventory: valid operations first, then refusals before any operation. */
class CliOptionDispatchTest {
    private static final String A = CliTestFixture.KNOWN_ARTIFACT_ID;
    private static final String B = CliTestFixture.KNOWN_TARGET_ID;
    private static final ObjectMapper JSON = new ObjectMapper();
    @TempDir Path root;
    private final CliOptionProbe probe = new CliOptionProbe();

    @BeforeEach
    void files() throws Exception {
        Files.createDirectories(root.resolve("src/main/java"));
        Files.writeString(root.resolve("src/main/java/Only.java"), "class Only { String marker = \"needle434\"; }\n");
        Files.writeString(root.resolve("claims.json"), "[{\"predicate\":\"has-kind\","
                + "\"subject\":{\"ref\":\"" + A + "\"},\"kind\":\"java.class\"}]");
    }

    private record Driver(String label, String domain, String operation, String[] argv) {
        @Override public String toString() { return label; }
    }

    private static Driver driver(String domain, String operation, String... argv) {
        return new Driver(String.join(" ", argv), domain, operation, argv);
    }

    // Selected from execute/handler requirements, not commandNames or a copied option allowlist.
    static Stream<Driver> paths() {
        return Stream.of(
                driver("index", "index", "index", "$ROOT"),
                driver("index", "index", "index", "reindex", "$ROOT"),
                driver("switch-project", "switchProject", "index", "bind", "$ROOT"),
                driver("status", "status", "index", "status"),
                driver("diagnostics", null, "index", "diagnose"),
                driver("switch-project", "switchProject", "switch-project", "$ROOT"),
                driver("search", "searchForAgent", "search", "OrderService"),
                driver("source-search", null, "source-search", "needle434", "--project-root", "$ROOT"),
                driver("architecture", "getArchitecture", "architecture"),
                driver("test-coverage", "getTestCoverage", "test-coverage", A),
                driver("fix-context", "assembleFixContext", "fix-context", A),
                driver("risk", "risk", "risk", A),
                driver("related-context", "assembleRelatedContext", "related-context", "explain OrderService"),
                driver("get", "get", "get", A),
                driver("get-fragment", "getCodeFragment", "get-fragment", A),
                driver("validate-refactoring", "validateRefactoring", "validate-refactoring", A,
                        "--change-type", "rename", "--new-name", "Orders"),
                driver("recommend-tests", "recommendTests", "recommend-tests", A),
                driver("find-unreferenced", "findUnreferenced", "find-unreferenced", "--mode", "no_incoming"),
                driver("smells", "detectSmells", "smells"),
                driver("check-facts", "checkFacts", "check-facts", "--predicate", "has-kind", "--subject", A,
                        "--kind", "java.class"),
                driver("check-facts", "checkFacts", "check-facts", "--claims", "$CLAIMS"),
                driver("explain-stack-trace", "explainStackTrace", "explain-stack-trace", "--text",
                        "java.lang.IllegalStateException\n\tat com.example.OrderService.run(OrderService.java:3)"),
                driver("describe-structure", "describeStructure", "describe-structure", A),
                driver("cluster-info", "listClusters", "cluster-info"),
                driver("cluster-info", "describeCluster", "cluster-info", "--cluster-id", "cluster-1"),
                driver("cluster-info", "clusterForArtifact", "cluster-info", "--artifact-id", A),
                driver("cluster-for-artifact", "clusterForArtifact", "cluster-for-artifact", A),
                driver("describe-cluster", "describeCluster", "describe-cluster", "cluster-1"),
                driver("list-clusters", "listClusters", "list-clusters"),
                driver("trace", "trace", "trace", A, B),
                driver("traverse", "traverse", "traverse", A),
                driver("traverse", "traverse", "traverse", A, B),
                driver("impact", "impact", "impact", A),
                driver("explain flow", "explainFlow", "explain", A),
                driver("explain related", "explainRelated", "explain", A, B),
                driver("trace-boundary-flow", "traceFromEntrypoint", "trace-boundary-flow", "--entrypoint", "/orders"),
                driver("trace-boundary-flow", "traceFromTable", "trace-boundary-flow", "--table", "orders"),
                driver("trace-from-entrypoint", "traceFromEntrypoint", "trace-from-entrypoint", "/orders"),
                driver("trace-from-table", "traceFromTable", "trace-from-table", "orders"),
                driver("structural-search", "structuralSearch", "structural-search", "--query",
                        "{\"match\":{\"kind\":\"java.class\"}}"),
                driver("resolve", "resolveSymbol", "resolve", "--name", "OrderService"),
                driver("status", "status", "status"),
                driver("diagnostics", null, "diagnostics"),
                driver("plugins", null, "plugins"),
                driver("plugins config-schema", null, "plugins", "config-schema", "struts-xml"),
                driver("plugins root-scope", null, "plugins", "root-scope", "mybatis"),
                driver("tool-docs", null, "tool-docs", "get_artifact"),
                driver("snapshot", null, "snapshot"),
                driver("snapshot export", "exportSnapshot", "snapshot", "export", "--out", "$BUNDLE"),
                driver("snapshot import", "importSnapshot", "snapshot", "import", "--in", "$BUNDLE"));
    }

    @ParameterizedTest(name = "valid {0}")
    @MethodSource("paths")
    void validDriverReachesItsIntendedPath(Driver driver) throws Exception {
        accepted(driver);
    }

    @ParameterizedTest(name = "unknown option {0}")
    @MethodSource("paths")
    void unknownValuedOptionRejectsBeforeWork(Driver driver) throws Exception {
        accepted(driver);
        probe.rejected(unknown("--bogus434", driver.domain()),
                append(resolve(driver.argv()), "--bogus434", "value"));
        assertThat(root.resolve("bundle.zip")).doesNotExist();
    }

    @ParameterizedTest(name = "foreign flag {0}")
    @MethodSource("paths")
    void globallyKnownFlagDoesNotGrantPermissionOnAnotherCommand(Driver driver) throws Exception {
        accepted(driver);
        String flag = driver.domain().equals("validate-refactoring") ? "--overwrite" : "--no-inferred";
        probe.rejected(unknown(flag, driver.domain()), append(resolve(driver.argv()), flag));
    }

    private void accepted(Driver driver) throws Exception {
        if (driver.operation() != null) {
            probe.accepted(driver.operation(), resolve(driver.argv()));
            return;
        }
        JsonNode payload = success(probe.invoke(resolve(driver.argv())));
        assertThat(probe.calls).isEmpty();
        switch (driver.domain()) {
            case "source-search" -> {
                assertThat(payload.path("total").asInt()).isEqualTo(1);
                assertThat(payload.path("returned").asInt()).isEqualTo(1);
                assertThat(payload.path("hits").get(0).path("path").asText()).isEqualTo("src/main/java/Only.java");
                assertThat(payload.path("hits").get(0).path("line").asInt()).isEqualTo(1);
            }
            case "diagnostics" -> {
                assertThat(payload.path("command").asText()).isEqualTo("diagnostics");
                assertThat(JSON.convertValue(payload.path("recoveryHintTypes"), List.class)).containsExactly(
                        "narrow_query", "try_surface", "continue", "inspect_artifact", "inspect_docs",
                        "refresh_index", "adjust_bounds");
            }
            case "plugins" -> assertThat(JSON.convertValue(payload.path("subcommands"), List.class))
                    .containsExactly("list", "docs", "config-schema", "root-scope");
            case "plugins config-schema" -> {
                assertThat(payload.path("pluginId").asText()).isEqualTo("struts-xml");
                assertThat(payload.path("configSchema").findValuesAsText("key"))
                        .containsExactlyInAnyOrder("filePatterns", "resolveByActionPath", "actionPathPatterns");
            }
            case "plugins root-scope" -> {
                assertThat(payload.path("pluginId").asText()).isEqualTo("mybatis");
                assertThat(payload.path("resolution").asText()).isEqualTo("legacy");
            }
            case "tool-docs" -> assertThat(payload.path("toolName").asText()).isEqualTo("get_artifact");
            case "snapshot" -> assertThat(JSON.convertValue(payload.path("subcommands"), List.class))
                    .containsExactly("export", "import");
            default -> throw new AssertionError("Missing positive assertion for " + driver);
        }
    }

    static Stream<Arguments> wrongModes() {
        Stream.Builder<Arguments> cases = Stream.builder();
        for (String option : List.of("--style", "--direction", "--max-depth")) {
            cases.add(Arguments.of("explain flow", "explainFlow", new String[]{"explain", A}, option,
                    option.equals("--style") ? "proof" : option.equals("--direction") ? "outgoing" : "2"));
        }
        for (String option : List.of("--min-score", "--max-hops", "--max-results", "--max-response-size")) {
            cases.add(Arguments.of("explain related", "explainRelated", new String[]{"explain", A, B}, option,
                    option.equals("--min-score") ? "0.5" : "2"));
        }
        for (String option : List.of("--predicate", "--subject", "--object", "--edge-type", "--kind", "--value", "--max-hops")) {
            cases.add(Arguments.of("check-facts file", "checkFacts", new String[]{"check-facts", "--claims", "$CLAIMS"},
                    option, option.equals("--max-hops") ? "2" : "ignored"));
        }
        cases.add(Arguments.of("list-clusters", "listClusters", new String[]{"cluster-info"}, "--members-offset", "2"));
        cases.add(Arguments.of("cluster-for-artifact", "clusterForArtifact",
                new String[]{"cluster-info", "--artifact-id", A}, "--max-members", "2"));
        cases.add(Arguments.of("describe-cluster", "describeCluster",
                new String[]{"cluster-info", "--cluster-id", "cluster-1"}, "--cursor", "cursor"));
        cases.add(Arguments.of("trace-from-table", "traceFromTable",
                new String[]{"trace-boundary-flow", "--table", "orders"}, "--method", "POST"));
        cases.add(Arguments.of("snapshot import", "importSnapshot",
                new String[]{"snapshot", "import", "--in", "$BUNDLE"}, "--out", "$BUNDLE"));
        cases.add(Arguments.of("snapshot export", "exportSnapshot",
                new String[]{"snapshot", "export", "--out", "$BUNDLE"}, "--in", "$BUNDLE"));
        return cases.build();
    }

    @ParameterizedTest(name = "{0} rejects {3}")
    @MethodSource("wrongModes")
    void modeSpecificFieldsCannotDisappear(String domain, String operation, String[] argv,
                                          String option, String value) throws Exception {
        probe.accepted(operation, resolve(argv));
        probe.rejected(unknown(option, domain), append(resolve(argv), option, resolve(new String[]{value})[0]));
    }

    @Test
    void unknownParentOptionPrecedesConflictingOrMissingSelectors() {
        probe.rejected(unknown("--bogus434", "cluster-info"), "cluster-info", "--cluster-id", "c",
                "--artifact-id", A, "--bogus434", "x");
        probe.rejected(unknown("--bogus434", "trace-boundary-flow"), "trace-boundary-flow", "--entrypoint", "e",
                "--table", "t", "--bogus434", "x");
        probe.rejected(unknown("--bogus434", "trace-boundary-flow"), "trace-boundary-flow", "--bogus434", "x");
        probe.rejected("--cluster-id and --artifact-id are mutually exclusive; pass at most one.",
                "cluster-info", "--cluster-id", "c", "--artifact-id", A);
        probe.rejected("--entrypoint and --table are mutually exclusive; pass exactly one.",
                "trace-boundary-flow", "--entrypoint", "e", "--table", "t");
        probe.rejected("exactly one of --entrypoint or --table is required.", "trace-boundary-flow");
    }

    @Test
    void refusalsPrecedeReadingInputFilesAndCreatingWriteTargets() throws Exception {
        String absent = root.resolve("absent.json").toString();
        probe.rejected(unknown("--predicate", "check-facts file"), "check-facts", "--claims", absent,
                "--predicate", "has-kind");
        probe.rejected(unknown("--bogus434", "structural-search"), "structural-search", "--query", "@" + absent,
                "--bogus434", "x");
        probe.rejected(unknown("--bogus434", "explain-stack-trace"), "explain-stack-trace", "--file", absent,
                "--bogus434", "x");
        Path target = root.resolve("uncreated");
        probe.accepted("index", "index", target.toString());
        probe.rejected(unknown("--bogus434", "index"), "index", target.toString(), "--bogus434", "x");
        probe.rejected(unknown("--bogus434", "snapshot export"), "snapshot", "export", "--out", target.toString(),
                "--bogus434", "x");
        probe.rejected(unknown("--bogus434", "snapshot import"), "snapshot", "import", "--in", target.toString(),
                "--overwrite", "--bogus434", "x");
        assertThat(target).doesNotExist();
    }

    static Stream<Arguments> positionalRoots() {
        return Stream.of(Arguments.of("index", new String[]{"index", "$ROOT"}),
                Arguments.of("index", new String[]{"index", "reindex", "$ROOT"}),
                Arguments.of("switch-project", new String[]{"index", "bind", "$ROOT"}),
                Arguments.of("switch-project", new String[]{"switch-project", "$ROOT"}),
                Arguments.of("snapshot", new String[]{"snapshot"}));
    }

    @ParameterizedTest(name = "ignored root on {0}: {1}")
    @MethodSource("positionalRoots")
    void ignoredRootOptionsNowRefuseIncludingWholeEqualsToken(String domain, String[] argv) {
        probe.rejected(unknown("--project-root", domain), append(resolve(argv), "--project-root", root.toString()));
        String equals = "--project-root=" + root;
        probe.rejected(unknown(equals, domain), append(resolve(argv), equals));
    }

    @ParameterizedTest
    @ValueSource(strings = {"export", "import"})
    void snapshotRootStillSelectsTheDefaultBundleBeforeOrAfterSubcommand(String action) throws Exception {
        Path bundle = root.resolve(RetrievalService.DEFAULT_BUNDLE_RELATIVE_PATH);
        String operation = action.equals("export") ? "exportSnapshot" : "importSnapshot";
        for (String[] argv : List.of(new String[]{"snapshot", action, "--project-root", root.toString()},
                new String[]{"snapshot", "--project-root", root.toString(), action})) {
            var call = probe.accepted(operation, argv);
            assertThat(call.arguments().getFirst()).isEqualTo(bundle);
            if (action.equals("import")) assertThat(call.arguments().get(1)).isEqualTo(false);
        }
        if (action.equals("import")) {
            var overwritten = probe.accepted("importSnapshot", "snapshot", "import", "--project-root", root.toString(), "--overwrite");
            assertThat(overwritten.arguments()).containsExactly(bundle, true);
        }
        assertThat(bundle).doesNotExist();
    }

    static Stream<Arguments> honoredRootPaths() {
        return Stream.of(
                Arguments.of("getArchitecture", 0, new String[]{"architecture"}),
                Arguments.of("getTestCoverage", 1, new String[]{"test-coverage", A}),
                Arguments.of("assembleFixContext", 3, new String[]{"fix-context", A}),
                Arguments.of("risk", 1, new String[]{"risk", A}),
                Arguments.of("assembleRelatedContext", 1, new String[]{"related-context", "explain Orders"}),
                Arguments.of("validateRefactoring", 6, new String[]{"validate-refactoring", A, "--change-type", "rename", "--new-name", "Orders"}),
                Arguments.of("recommendTests", 3, new String[]{"recommend-tests", A}),
                Arguments.of("getCodeFragment", 0, new String[]{"get-fragment", A}),
                Arguments.of("assembleReviewContext", 6, new String[]{"review-context", "--role", "code-reviewer",
                        "--target", A + ":artifactId"}),
                Arguments.of("assembleReviewContext", 6, new String[]{"assemble-review-context", "--role", "code-reviewer",
                        "--target", A + ":artifactId"}));
    }

    @ParameterizedTest(name = "root reaches {0} through {2}")
    @MethodSource("honoredRootPaths")
    void supportedRootOptionsReachTheirExistingConsumers(String operation, int rootArgument, String[] argv) throws Exception {
        var call = probe.accepted(operation, append(argv, "--project-root", root.toString()));
        assertThat(call.arguments().get(rootArgument)).isEqualTo(root);
    }

    @ParameterizedTest
    @ValueSource(strings = {"json", "markdown", "plain"})
    void fragmentFormatsAreValidatedButKeepTheExistingJsonPayload(String format) throws Exception {
        JsonNode payload = success(CliTestFixture.run(CliTestFixture.facade(), "get-fragment", A, "--format", format));
        assertThat(payload.path("artifactId").asText()).isEqualTo(A);
        assertThat(payload.path("content").asText())
                .isEqualTo("// stub fragment line 1\n// stub fragment line 2\n// stub fragment line 3");
        assertThat(payload.path("lineStart").asInt()).isEqualTo(1);
        assertThat(payload.path("lineEnd").asInt()).isEqualTo(3);
        probe.accepted("getCodeFragment", "get-fragment", A, "--format", format);
    }

    @ParameterizedTest
    @ValueSource(strings = {"bogus", "text"})
    void invalidFragmentFormatRefusesBeforeRetrieval(String format) {
        probe.rejected("Invalid --format: " + format + " (expected json|markdown|plain)",
                "get-fragment", A, "--format", format);
    }

    @Test
    void toolDocsDoesNotPretendToSupportFormatAndSearchDoesNotAcceptLexical() throws Exception {
        success(probe.invoke("tool-docs", "get_artifact"));
        probe.rejected(unknown("--format", "tool-docs"), "tool-docs", "get_artifact", "--format", "json");
        probe.accepted("searchForAgent", "search", "OrderService");
        probe.rejected(unknown("--include-lexical", "search"), "search", "OrderService", "--include-lexical");
    }

    @ParameterizedTest
    @ValueSource(strings = {"review-context", "assemble-review-context"})
    void reviewAliasesKeepTheirIndependentStrictParser(String command) throws Exception {
        probe.accepted("assembleReviewContext", command, "--role", "code-reviewer", "--target", A + ":artifactId");
        var result = probe.invoke(command, "--role", "code-reviewer", "--target", A + ":artifactId", "--bogus434", "x");
        assertThat(result.exitCode()).isEqualTo(2);
        assertThat(result.stderr()).startsWith("Unknown option: --bogus434" + System.lineSeparator() + "  review-context --role <code-reviewer>");
        assertThat(result.stdout()).isEmpty();
        assertThat(probe.calls).isEmpty();
    }

    @Test
    void existingLocalParsersKeepTheirOwnUnknownOptionDiagnostic() throws Exception {
        Path empty = Files.createDirectory(root.resolve("empty"));
        JsonNode loc = success(probe.invoke("loc", empty.toString(), "--json"));
        assertThat(loc.has("productionJavaLoc")).isTrue();
        assertThat(loc.get("productionJavaLoc").isIntegralNumber()).isTrue();
        assertThat(loc.get("productionJavaLoc").intValue()).isZero();
        JsonNode trace = success(probe.invoke("mcp-trace", "--dir", empty.toString(), "--json"));
        assertThat(trace.has("sessionsRead")).isTrue();
        assertThat(trace.get("sessionsRead").isIntegralNumber()).isTrue();
        assertThat(trace.get("sessionsRead").intValue()).isZero();
        for (String[] argv : List.of(new String[]{"loc", empty.toString(), "--bogus434"},
                new String[]{"mcp-trace", "--dir", empty.toString(), "--bogus434"},
                new String[]{"link-census", "--bogus434"})) {
            probe.rejected("Unknown option: --bogus434", argv);
        }
    }

    @Test
    void qStillCompilesAndDelegatesWithoutChangingItsGrammar() throws Exception {
        var result = probe.invoke("q", "(find OrderService :kind java.class)");
        assertThat(probe.calls).extracting(CliOptionProbe.Call::operation).containsExactly("searchForAgent");
        assertThat(probe.calls.getFirst().arguments().subList(0, 2)).containsExactly("OrderService", null);
        var controls = (io.effective.retrieval.core.api.model.RetrievalControls) probe.calls.getFirst().arguments().get(3);
        assertThat(controls.queryFilters().kindFilter()).containsExactly("java.class");
        assertThat(result.exitCode()).isEqualTo(1);
        assertThat(result.stderr()).isEqualTo("Command failed: 434 boundary reached: searchForAgent" + System.lineSeparator());
        JsonNode payload = JSON.readTree(result.stdout());
        assertThat(payload.path("command").asText()).isEqualTo("search");
        assertThat(payload.path("message").asText()).isEqualTo("434 boundary reached: searchForAgent");
        var invalid = probe.invoke("q", "(find OrderService :bogus434 x)");
        assertThat(invalid.exitCode()).isEqualTo(2);
        assertThat(JSON.readTree(invalid.stdout()).path("error").asText()).isEqualTo("unknown_key");
        assertThat(probe.calls).isEmpty();
    }

    private String[] resolve(String[] argv) {
        return Arrays.stream(argv).map(value -> switch (value) {
            case "$ROOT" -> root.toString();
            case "$CLAIMS" -> root.resolve("claims.json").toString();
            case "$BUNDLE" -> root.resolve("bundle.zip").toString();
            default -> value;
        }).toArray(String[]::new);
    }

    private static String[] append(String[] argv, String... more) {
        return Stream.concat(Arrays.stream(argv), Arrays.stream(more)).toArray(String[]::new);
    }

    private static String unknown(String option, String domain) {
        return "Unknown option: " + option + " (command: " + domain + ")";
    }

    private static JsonNode success(CliTestFixture.Invocation invocation) throws Exception {
        assertThat(invocation.exitCode()).as("stderr=%s", invocation.stderr()).isZero();
        assertThat(invocation.stderr()).isEmpty();
        return JSON.readTree(invocation.stdout());
    }
}
