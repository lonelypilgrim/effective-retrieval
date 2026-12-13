package io.effective.retrieval.cli;

import io.effective.retrieval.core.api.model.DiagnosticSummary;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.IndexingValidationSummary;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class JavaRetrievalCliEntrypointTest {
    @TempDir
    Path tempDir;

    @Test
    void noArgumentsReturnUsageWithoutPlaceholderOutput() {
        CliEntrypointFixture.CapturingFacade facade = CliEntrypointFixture.facade();
        Invocation invocation = invoke(facade);

        assertThat(invocation.exitCode()).isEqualTo(2);
        assertThat(invocation.stdout()).isEmpty();
        assertThat(invocation.stderr()).contains("Usage: java-retrieval <command>");
        assertThat(invocation.stderr()).contains("search");
        assertThat(invocation.stderr()).doesNotContain("java-retrieval\n");
    }

    @Test
    void unknownCommandReturnsStableDiagnostic() {
        Invocation invocation = invoke(CliEntrypointFixture.facade(), "unknown");

        assertThat(invocation.exitCode()).isEqualTo(2);
        assertThat(invocation.stdout()).isEmpty();
        assertThat(invocation.stderr()).contains("Unknown command: unknown");
        assertThat(invocation.stderr()).contains("Supported commands:");
    }

    @Test
    void searchCommandRoutesThroughFacadeAndExistingRenderer() {
        CliEntrypointFixture.CapturingFacade facade = CliEntrypointFixture.facade();

        // 126: --format plain to get the operator text rendering (default is now JSON)
        Invocation invocation = invoke(facade, "search", "order", "--kind", "java.class",
                "--module", "orders", "--max-results", "1", "--max-response-size", "4096",
                "--format", "plain");

        assertThat(invocation.exitCode()).isEqualTo(0);
        assertThat(invocation.stderr()).isEmpty();
        assertThat(facade.searchCalls).isEqualTo(1);
        assertThat(facade.query).isEqualTo("order");
        // 091a (I2): --kind now lands in QueryFilters.kindFilter; the positional kind arg is null.
        assertThat(facade.kind).isNull();
        assertThat(facade.controls.queryFilters().kindFilter()).containsExactly("java.class");
        assertThat(facade.module).isEqualTo("orders");
        assertThat(facade.controls.maxResults()).isEqualTo(1);
        assertThat(facade.controls.maxResponseSize()).isEqualTo(4096);
        assertThat(invocation.stdout()).contains("java.class:OrderService");
        assertThat(invocation.stdout()).contains("[HIGH] java.class:OrderService");
    }

    @Test
    void architectureCommandRoutesThroughFacadeAndRendersTheNotIndexedEnvelope() {
        // The capturing facade wraps an unwired RetrievalService → getArchitecture() returns the
        // architecture.not_indexed envelope; the command dispatch + renderer are exercised end-to-end.
        CliEntrypointFixture.CapturingFacade facade = CliEntrypointFixture.facade();

        // 126: --format plain to get the operator text rendering (default is now JSON)
        Invocation invocation = invoke(facade, "architecture", "--format", "plain");

        assertThat(invocation.exitCode()).isEqualTo(0);
        assertThat(invocation.stderr()).isEmpty();
        assertThat(invocation.stdout())
                .contains("architecture.not_indexed")
                .contains("run `index` first");
    }

    @Test
    void malformedSearchOptionReturnsNonSuccessWithoutCallingFacade() {
        CliEntrypointFixture.CapturingFacade facade = CliEntrypointFixture.facade();

        Invocation invocation = invoke(facade, "search", "order", "--max-results", "0");

        assertThat(invocation.exitCode()).isEqualTo(2);
        assertThat(facade.searchCalls).isZero();
        assertThat(invocation.stdout()).isEmpty();
        assertThat(invocation.stderr()).contains("Invalid value for --max-results");
    }

    @Test
    void representativeCommandFamiliesDoNotPrintEntrypointPlaceholder() {
        CliEntrypointFixture.CapturingFacade facade = CliEntrypointFixture.facade();

        // 126: use --format plain for operator text rendering (default is now JSON)
        assertThat(invoke(facade, "status", "--format", "plain").stdout()).contains("artifactGenerationId=artifacts-1");
        assertThat(invoke(facade, "diagnostics", "--format", "plain").stdout()).contains("Recovery hint types:");
        assertThat(invoke(facade, "plugins", "--format", "plain").stdout()).contains("Plugin commands:");
        assertThat(invoke(facade, "index").stderr()).contains("Missing required argument: project-root");
        assertThat(invoke(facade, "status", "--format", "plain").stdout()).doesNotContain("java-retrieval\n");
    }

    @Test
    void statusRendersDiagnosticSummariesInValidationSummary() {
        CliEntrypointFixture.CapturingFacade facade = CliEntrypointFixture.facade();
        facade.status = new RetrievalStatus("artifacts-1", "graph-1", "fresh", List.of(),
                new IndexingValidationSummary("generation-1", "artifacts-1", "graph-1",
                        GenerationFreshnessState.CURRENT, 7, List.of("java-source"), 1, Map.of("java.class", 1),
                        1, 1, Map.of("calls", 1), Map.of("java.call_resolution_fallback", 10),
                        List.of(
                                new DiagnosticSummary("java.ambiguous_call_reference", 10, 15, 25),
                                new DiagnosticSummary("java.call_resolution_fallback", 10, 90, 100)),
                        List.of(new IndexingValidationSummary.PluginStatusSummary("java-source", "0.1.0",
                                "COMPLETED", 1, 1, 10)),
                        Map.of("maven-inferred", 1), false,
                        IndexingValidationSummary.Truncation.none(100),
                        List.of("Inspect diagnosticSummaries for omitted diagnostic counts before requesting individual diagnostics.")));

        // 126: use --format plain for the text renderer that includes diagnosticSummaries
        Invocation invocation = invoke(facade, "status", "--format", "plain");

        assertThat(invocation.exitCode()).isEqualTo(0);
        assertThat(invocation.stdout()).contains(
                "diagnosticSummaries=[java.ambiguous_call_reference:10:15:25|"
                        + "java.call_resolution_fallback:10:90:100]");
    }

    @Test
    void locCommandRendersHumanSummaryAndSortedModuleRowsForSyntheticFixture() throws Exception {
        writeSyntheticProject(tempDir);

        // 126: use --format plain for the human text LOC output (default is now JSON)
        Invocation invocation = invoke(CliEntrypointFixture.facade(), "loc", tempDir.toString(), "--format", "plain");

        assertThat(invocation.exitCode()).isEqualTo(0);
        assertThat(invocation.stderr()).isEmpty();
        assertThat(invocation.stdout()).contains(
                "productionJavaLoc=7, executableTestLoc=8, ratio=1.143, minimumRatio=2.000, "
                        + "passes=false, requiredTestLoc=14, testLocGap=6");
        assertThat(invocation.stdout()).containsSubsequence(
                "module=module-a, productionJavaLoc=4, executableTestLoc=4, ratio=1.000, testLocGap=4",
                "module=module-b, productionJavaLoc=3, executableTestLoc=4, ratio=1.333, testLocGap=2");
    }

    @Test
    void locCommandRendersCompactJsonForSyntheticFixture() throws Exception {
        writeSyntheticProject(tempDir);

        // 126: --json now emits the unified locPayload JSON (same as --format json); verify it parses
        Invocation invocation = invoke(CliEntrypointFixture.facade(), "loc", tempDir.toString(), "--json");

        assertThat(invocation.exitCode()).isEqualTo(0);
        assertThat(invocation.stderr()).isEmpty();
        // Must be valid JSON with the expected fields
        String json = invocation.stdout().strip();
        assertThat(json).startsWith("{");
        assertThat(json).contains("\"productionJavaLoc\":7");
        assertThat(json).contains("\"executableTestLoc\":8");
        assertThat(json).contains("\"passes\":false");
        assertThat(json).contains("\"testLocGap\":6");
        assertThat(json).contains("\"modules\":[");
    }

    @Test
    void locCommandEnforceReturnsFailureAndExactGapWhenThresholdFails() throws Exception {
        writeSyntheticProject(tempDir);

        // 126: use --format plain for human text; --enforce still triggers failure exit
        Invocation invocation = invoke(CliEntrypointFixture.facade(), "loc", tempDir.toString(),
                "--enforce", "--format", "plain");

        assertThat(invocation.exitCode()).isEqualTo(1);
        assertThat(invocation.stderr()).isEmpty();
        assertThat(invocation.stdout()).contains("passes=false", "testLocGap=6");
    }

    @Test
    void locCommandAcceptsOptionsBeforeRootAndAppliesCustomMinimumRatio() throws Exception {
        writeSyntheticProject(tempDir);

        // 126: use --format plain to get the human text output; options still apply
        Invocation invocation = invoke(CliEntrypointFixture.facade(), "loc", "--minimum-ratio", "1.1",
                "--enforce", "--format", "plain", tempDir.toString());

        assertThat(invocation.exitCode()).isEqualTo(0);
        assertThat(invocation.stderr()).isEmpty();
        assertThat(invocation.stdout()).contains(
                "productionJavaLoc=7, executableTestLoc=8, ratio=1.143, minimumRatio=1.100, "
                        + "passes=true, requiredTestLoc=8, testLocGap=0",
                "module=module-a, productionJavaLoc=4, executableTestLoc=4, ratio=1.000, testLocGap=1",
                "module=module-b, productionJavaLoc=3, executableTestLoc=4, ratio=1.333, testLocGap=0");
    }

    @Test
    void locCommandRejectsDuplicateRootAndUnknownOption() throws Exception {
        writeSyntheticProject(tempDir);

        Invocation duplicateRoot = invoke(CliEntrypointFixture.facade(), "loc", tempDir.toString(),
                tempDir.resolve("other").toString());
        Invocation unknownOption = invoke(CliEntrypointFixture.facade(), "loc", tempDir.toString(), "--verbose");

        assertThat(duplicateRoot.exitCode()).isEqualTo(2);
        assertThat(duplicateRoot.stdout()).isEmpty();
        assertThat(duplicateRoot.stderr()).contains("Unexpected argument:");
        assertThat(unknownOption.exitCode()).isEqualTo(2);
        assertThat(unknownOption.stdout()).isEmpty();
        assertThat(unknownOption.stderr()).contains("Unknown option: --verbose");
    }

    @Test
    void locCommandRejectsInvalidRootAndInvalidMinimumRatio() {
        Invocation missingRoot = invoke(CliEntrypointFixture.facade(), "loc", tempDir.resolve("missing").toString());
        Invocation badRatio = invoke(CliEntrypointFixture.facade(), "loc", tempDir.toString(),
                "--minimum-ratio", "zero");

        assertThat(missingRoot.exitCode()).isEqualTo(2);
        assertThat(missingRoot.stdout()).isEmpty();
        assertThat(missingRoot.stderr()).contains("Invalid project root");
        assertThat(badRatio.exitCode()).isEqualTo(2);
        assertThat(badRatio.stdout()).isEmpty();
        assertThat(badRatio.stderr()).contains("Invalid value for --minimum-ratio");
    }

    @Test
    void locCommandRejectsMissingMinimumRatioValueWithoutCountingFiles() throws Exception {
        writeSyntheticProject(tempDir);

        Invocation invocation = invoke(CliEntrypointFixture.facade(), "loc", tempDir.toString(), "--minimum-ratio");

        assertThat(invocation.exitCode()).isEqualTo(2);
        assertThat(invocation.stdout()).isEmpty();
        assertThat(invocation.stderr()).contains("Missing value for --minimum-ratio");
    }

    @Test
    void locCommandRejectsNonPositiveAndNonFiniteMinimumRatios() {
        Invocation negative = invoke(CliEntrypointFixture.facade(), "loc", tempDir.toString(),
                "--minimum-ratio", "-1");
        Invocation nan = invoke(CliEntrypointFixture.facade(), "loc", tempDir.toString(),
                "--minimum-ratio", "NaN");

        assertThat(negative.exitCode()).isEqualTo(2);
        assertThat(negative.stdout()).isEmpty();
        assertThat(negative.stderr()).contains("Invalid value for --minimum-ratio: -1");
        assertThat(nan.exitCode()).isEqualTo(2);
        assertThat(nan.stdout()).isEmpty();
        assertThat(nan.stderr()).contains("Invalid value for --minimum-ratio: NaN");
    }

    @Test
    void indexCommandUsesDefaultRuntimeFactoryWithSqlSchemaPluginOnClasspath() throws Exception {
        write(tempDir.resolve("pom.xml"), pom());
        write(tempDir.resolve("db/schema.sql"), """
                CREATE TABLE SALES.ORDERS (
                  ID BIGINT PRIMARY KEY,
                  STATUS VARCHAR(32)
                );
                """);

        // 126: use --format plain for the text rendering that contains artifactKindCounts
        Invocation invocation = invoke(
                RetrievalCliFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault()),
                "index",
                tempDir.toString(), "--format", "plain");

        assertThat(invocation.exitCode()).isEqualTo(0);
        assertThat(invocation.stderr()).isEmpty();
        assertThat(invocation.stdout()).contains(
                "artifactKindCounts={db.table:1}",
                "sql-schema",
                "sql-schema:0.2.0:COMPLETED:1:0:1");
    }

    private static Invocation invoke(RetrievalCliFacade facade, String... args) {
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        int exitCode = JavaRetrievalCli.execute(args, facade,
                new PrintStream(stdout, true, StandardCharsets.UTF_8),
                new PrintStream(stderr, true, StandardCharsets.UTF_8));
        return new Invocation(exitCode, stdout.toString(StandardCharsets.UTF_8), stderr.toString(StandardCharsets.UTF_8));
    }

    private record Invocation(int exitCode, String stdout, String stderr) {
    }

    private static void writeSyntheticProject(Path root) throws Exception {
        write(root.resolve("module-a/src/main/java/example/App.java"), """
                package example;

                import java.util.List;

                // ignored comment
                @Deprecated
                public class App {
                    public void run() {
                        if (true) {
                            call();
                        }
                    }
                }
                """);
        write(root.resolve("module-a/src/test/java/example/AppTest.java"), """
                package example;

                import org.junit.jupiter.api.Test;

                class AppTest {
                    @Test
                    void runs() {
                        new App().run();
                        assert true;
                    }
                }
                """);
        write(root.resolve("module-b/src/main/java/example/B.java"), """
                package example;

                public class B {
                    int value() {
                        return 1;
                    }
                }
                """);
        write(root.resolve("module-b/tests/example/BSpec.java"), """
                package example;

                class BSpec {
                    void value() {
                        int value = new B().value();
                        assert value == 1;
                    }
                }
                """);
    }

    private static void write(Path path, String content) throws Exception {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);
    }

    private static String pom() {
        return """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>synthetic</groupId>
                  <artifactId>sql-schema-smoke</artifactId>
                  <version>1.0.0</version>
                </project>
                """;
    }
}
