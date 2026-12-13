package contract;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.mcp.tools.QualityReportTool;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 211: additive INFORMATIONAL per-module LOC breakdown on the {@code quality_report}
 * read model. The project-wide verdict ({@code passed}) stays AUTHORITATIVE and unchanged;
 * the per-module {@code modules} array is advisory only and never flips {@code passed}.
 */
class QualityReportPerModuleContractTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir
    Path tempDir;

    // ---- US1: exact per-module tuples, deterministic ordering (AC1 / SC-001) ----
    @Test
    void modulesArrayHoldsExactPerModuleTuplesInModuleNameOrder() throws Exception {
        // setup: 2-module synthetic project (mirrors FeatureLocCounterTest.writeSyntheticProject)
        writeTwoModuleProject(tempDir);

        // action
        Map<String, Object> payload = new QualityReportTool().report(tempDir, null);

        // verification: exactly two entries, exact values, in ascending module-name order
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> modules = (List<Map<String, Object>>) payload.get("modules");
        assertThat(modules).containsExactly(
                Map.of("module", "module-a", "productionJavaLoc", 4, "executableTestLoc", 4,
                        "ratio", "1.000", "meetsMinimum", false),
                Map.of("module", "module-b", "productionJavaLoc", 3, "executableTestLoc", 4,
                        "ratio", "1.333", "meetsMinimum", false));
    }

    // ---- US2: informational, never authoritative (AC / SC-003) ----
    @Test
    void perModuleMeetsMinimumNeverFlipsAuthoritativeAggregatePassed() throws Exception {
        // setup: aggregate 16 test / 6 prod = 2.667 >= 2.0 (PASS) yet module-a is sub-2:1.
        // module-a: 4 prod / 4 test (ratio 1.0, meetsMinimum false)
        // module-c: 2 prod / 12 test (ratio 6.0, meetsMinimum true)
        writeFourLineClass(tempDir.resolve("module-a/src/main/java/example/App.java"), "App");
        writeFourLineClass(tempDir.resolve("module-a/src/test/java/example/AppTest.java"), "AppTest");
        writeTwoLineClass(tempDir.resolve("module-c/src/main/java/example/C.java"), "C");
        writeTwelveLineTest(tempDir.resolve("module-c/src/test/java/example/CTest.java"));

        // action
        Map<String, Object> payload = new QualityReportTool().report(tempDir, null);

        // verification: aggregate passes; per-module flag still reports the lean module
        assertThat(payload.get("passed")).isEqualTo(true);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> modules = (List<Map<String, Object>>) payload.get("modules");
        assertThat(modules).contains(
                Map.of("module", "module-a", "productionJavaLoc", 4, "executableTestLoc", 4,
                        "ratio", "1.000", "meetsMinimum", false),
                Map.of("module", "module-c", "productionJavaLoc", 2, "executableTestLoc", 12,
                        "ratio", "6.000", "meetsMinimum", true));
    }

    // ---- Back-compat: project-wide fields unchanged; aggregate == sum of modules (AC2 / SC-002) ----
    @Test
    void projectWideFieldsRemainUnchangedAndAggregateEqualsSumOfModules() throws Exception {
        // setup
        writeTwoModuleProject(tempDir);

        // action
        Map<String, Object> payload = new QualityReportTool().report(tempDir, null);

        // verification: the six pre-feature project-wide fields keep identical values
        assertThat(payload.get("productionJavaLoc")).isEqualTo(7);
        assertThat(payload.get("executableTestLoc")).isEqualTo(8);
        assertThat(payload.get("testToProductionRatio")).isEqualTo("1.143");
        assertThat(payload.get("minimumRatio")).isEqualTo("2.000");
        assertThat(payload.get("passed")).isEqualTo(false);
        assertThat(payload.get("testLocGap")).isEqualTo(6);

        // aggregate == sum of per-module counts (G5)
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> modules = (List<Map<String, Object>>) payload.get("modules");
        int prodSum = modules.stream().mapToInt(m -> (int) m.get("productionJavaLoc")).sum();
        int testSum = modules.stream().mapToInt(m -> (int) m.get("executableTestLoc")).sum();
        assertThat(prodSum).isEqualTo(payload.get("productionJavaLoc"));
        assertThat(testSum).isEqualTo(payload.get("executableTestLoc"));
    }

    // ---- Feature 264: additive linkResolution block present; LOC verdict keys byte-unchanged ----
    @Test
    void additiveLinkResolutionBlockIsPresentAndDoesNotAlterTheLocVerdict() throws Exception {
        // setup: the same two-module project; it has NO on-disk manifest → linkResolution is not-indexed.
        writeTwoModuleProject(tempDir);

        // action
        Map<String, Object> payload = new QualityReportTool().report(tempDir, null);

        // verification: every pre-existing key keeps its exact value (additive-only, FR-007/SC-005).
        assertThat(payload.get("productionJavaLoc")).isEqualTo(7);
        assertThat(payload.get("executableTestLoc")).isEqualTo(8);
        assertThat(payload.get("testToProductionRatio")).isEqualTo("1.143");
        assertThat(payload.get("minimumRatio")).isEqualTo("2.000");
        assertThat(payload.get("passed")).isEqualTo(false);
        assertThat(payload.get("testLocGap")).isEqualTo(6);
        assertThat(payload).containsKey("modules");

        // and the additive block is present with the explicit not-indexed state (no manifest on disk).
        assertThat(payload).containsKey("linkResolution");
        @SuppressWarnings("unchecked")
        Map<String, Object> linkResolution = (Map<String, Object>) payload.get("linkResolution");
        assertThat(linkResolution.get("available")).isEqualTo(false);
        assertThat(linkResolution.get("unavailableReason")).isEqualTo("not-indexed");
        assertThat(linkResolution.get("resolutionRate")).isEqualTo("n/a");
        assertThat((Map<?, ?>) linkResolution.get("reasonCounts")).isEmpty();
        assertThat((Map<?, ?>) linkResolution.get("byLinkType")).isEmpty();
    }

    // ---- Boundedness: all modules emitted, response within maxResponseSize (SC-004 / G7) ----
    @Test
    void manyModulePayloadEmitsAllModulesWithinResponseBound() throws Exception {
        // setup: 30 modules, each 1 prod / 2 test, so no module is silently capped.
        int moduleCount = 30;
        for (int i = 0; i < moduleCount; i++) {
            String mod = String.format("module-%02d", i);
            writeTwoLineClass(tempDir.resolve(mod + "/src/main/java/example/M.java"), "M");
            writeFourLineClass(tempDir.resolve(mod + "/src/test/java/example/MTest.java"), "MTest");
        }
        QualityReportTool tool = new QualityReportTool();

        // action
        Map<String, Object> payload = tool.report(tempDir, null);

        // verification: every module emitted (no truncation cap)
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> modules = (List<Map<String, Object>>) payload.get("modules");
        assertThat(modules).hasSize(moduleCount);

        // CONSERVATIVE PROXY for the MCP size gate: a plain Jackson serialization of the payload,
        // NOT the real McpResponseSizer/McpResponseTruncator byte count. The real gateway-bounded
        // length is <= this proxy for this flat payload; asserting the proxy stays under the bound
        // is therefore a safe (over-)approximation that all modules fit without truncation.
        byte[] serialized = JSON.writeValueAsBytes(payload);
        assertThat(serialized.length).isLessThanOrEqualTo(tool.maxResponseSize());
    }

    // ---- Schema additivity: modules declared in properties (NOT required), item shape correct ----
    @Test
    void schemaDeclaresModulesArrayInPropertiesButNotInRequired() throws Exception {
        // setup
        JsonNode schema = JSON.readTree(
                ContractSnapshotSupport.readSchema("quality_report.schema.json"));
        JsonNode output = schema.path("outputSchema");

        // verification: modules is an additive optional property (present in properties, absent from required)
        JsonNode modules = output.path("properties").path("modules");
        assertThat(output.path("properties").has("modules")).isTrue();
        assertThat(modules.path("type").asText()).isEqualTo("array");

        assertThat(JSON.convertValue(output.path("required"), List.class))
                .doesNotContain("modules");

        // the item shape declares exactly the five contract sub-fields
        JsonNode item = modules.path("items");
        assertThat(item.path("additionalProperties").asBoolean()).isFalse();
        assertThat(JSON.convertValue(item.path("required"), List.class))
                .containsExactly("module", "productionJavaLoc", "executableTestLoc", "ratio", "meetsMinimum");
        JsonNode props = item.path("properties");
        assertThat(props.path("module").path("type").asText()).isEqualTo("string");
        assertThat(props.path("productionJavaLoc").path("type").asText()).isEqualTo("integer");
        assertThat(props.path("executableTestLoc").path("type").asText()).isEqualTo("integer");
        assertThat(props.path("ratio").path("type").asText()).isEqualTo("string");
        assertThat(props.path("meetsMinimum").path("type").asText()).isEqualTo("boolean");
    }

    // ---- Feature 265 US1: production `*-tests-support` module counts as production (MCP oracle) ----
    @Test
    void productionTestsSupportModuleUnderProductionRootCountsAsProductionAtMcpSurface() throws Exception {
        // setup: a Maven reactor with a conventional module AND a *-tests-support PRODUCTION module whose
        // path+package contain `tests` but whose code lives under a src/main/java (java.source) root.
        // Drives the defect at the MCP `quality_report` surface, not just the CLI (US1 acceptance reads
        // "When quality_report runs"). Under the OLD substring rule the `tests`-named module was test LOC.
        writeReactorPom(tempDir, "app", "app-tests-support");
        writeModulePom(tempDir.resolve("app"));
        writeFourLineClass(tempDir.resolve("app/src/main/java/example/App.java"), "App");
        writeModulePom(tempDir.resolve("app-tests-support"));
        writeFourLineClass(
                tempDir.resolve("app-tests-support/src/main/java/com/acme/tests/Helper.java"), "Helper");

        // action
        Map<String, Object> payload = new QualityReportTool().report(tempDir, null);

        // verification: BOTH files are production; 0 test LOC; ratio 0/8 = 0.000; not passing.
        assertThat(payload.get("productionJavaLoc")).isEqualTo(8);
        assertThat(payload.get("executableTestLoc")).isEqualTo(0);
        assertThat(payload.get("testToProductionRatio")).isEqualTo("0.000");
        assertThat(payload.get("passed")).isEqualTo(false);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> modules = (List<Map<String, Object>>) payload.get("modules");
        assertThat(modules).containsExactly(
                Map.of("module", "app", "productionJavaLoc", 4, "executableTestLoc", 0,
                        "ratio", "0.000", "meetsMinimum", false),
                Map.of("module", "app-tests-support", "productionJavaLoc", 4, "executableTestLoc", 0,
                        "ratio", "0.000", "meetsMinimum", false));
    }

    // ---- Feature 265 US2: Gradle conventional layout attribution (MCP oracle) ----
    @Test
    void gradleConventionalLayoutAttributesProductionAndTestAtMcpSurface() throws Exception {
        // setup: a pure Gradle project (settings.gradle including `app`, NO pom). app/src/main/java →
        // production via the gradle-inferred java.source Tier-1 root; app/src/test/java → test via the
        // Tier-2 src/test segment (the Gradle detector emits no java.test root). US2 acceptance reads
        // "When quality_report runs".
        write(tempDir.resolve("settings.gradle"), "rootProject.name = 'demo'\ninclude 'app'\n");
        write(tempDir.resolve("app/build.gradle"), "plugins { id 'java' }\n");
        writeFourLineClass(tempDir.resolve("app/src/main/java/example/Svc.java"), "Svc");
        writeTwelveLineTest(tempDir.resolve("app/src/test/java/example/CTest.java"));

        // action
        Map<String, Object> payload = new QualityReportTool().report(tempDir, null);

        // verification: 4 prod / 12 test → ratio 3.000, passes; single module `app`.
        assertThat(payload.get("productionJavaLoc")).isEqualTo(4);
        assertThat(payload.get("executableTestLoc")).isEqualTo(12);
        assertThat(payload.get("testToProductionRatio")).isEqualTo("3.000");
        assertThat(payload.get("passed")).isEqualTo(true);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> modules = (List<Map<String, Object>>) payload.get("modules");
        assertThat(modules).containsExactly(
                Map.of("module", "app", "productionJavaLoc", 4, "executableTestLoc", 12,
                        "ratio", "3.000", "meetsMinimum", true));
    }

    // ---- fixtures ----

    /** A reactor (aggregator) root pom that declares {@code modules} so Maven detection recurses. */
    private static void writeReactorPom(Path root, String... modules) throws Exception {
        StringBuilder moduleXml = new StringBuilder();
        for (String module : modules) {
            moduleXml.append("    <module>").append(module).append("</module>\n");
        }
        write(root.resolve("pom.xml"), """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <packaging>pom</packaging>
                  <modules>
                %s  </modules>
                </project>
                """.formatted(moduleXml.toString()));
    }

    private static void writeModulePom(Path moduleDir) throws Exception {
        write(moduleDir.resolve("pom.xml"), """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                </project>
                """);
    }

    /** 2-module synthetic project: module-a 4 prod / 4 test, module-b 3 prod / 4 test (7 prod / 8 test). */
    private static void writeTwoModuleProject(Path root) throws Exception {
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

    /** A class with exactly 4 executable LOC. */
    private static void writeFourLineClass(Path path, String name) throws Exception {
        write(path, """
                package example;

                class %s {
                    void run() {
                        int x = 1;
                        assert x == 1;
                    }
                }
                """.formatted(name));
    }

    /** A class with exactly 2 executable LOC ({@code class X} + the field line). */
    private static void writeTwoLineClass(Path path, String name) throws Exception {
        write(path, """
                package example;

                class %s {
                    int value = 1;
                }
                """.formatted(name));
    }

    /** A test class with exactly 12 executable LOC. */
    private static void writeTwelveLineTest(Path path) throws Exception {
        write(path, """
                package example;

                class CTest {
                    void a() {
                        int v1 = 1;
                        int v2 = 2;
                        int v3 = 3;
                        int v4 = 4;
                        int v5 = 5;
                        int v6 = 6;
                        int v7 = 7;
                        int v8 = 8;
                        int v9 = 9;
                        assert v1 + v2 + v3 + v4 + v5 + v6 + v7 + v8 + v9 == 45;
                    }
                }
                """);
    }

    private static void write(Path path, String content) throws Exception {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);
    }
}
