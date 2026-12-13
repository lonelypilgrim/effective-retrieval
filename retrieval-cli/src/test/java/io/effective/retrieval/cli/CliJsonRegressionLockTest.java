package io.effective.retrieval.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

/**
 * 126 T008a: regression-lock tests capturing the exact pre-fix bugs so the fix is proven.
 *
 * <p>Each assertion was DESIGNED to fail before the T009–T011 implementation:
 * <ul>
 *   <li>(a) {@code trace} / {@code traverse} must NOT emit record {@code .toString()} text (L389/L429 bug)</li>
 *   <li>(b) cluster + describe-structure must be compact JSON, NOT pretty-printed (no {@code \n  } indentation)</li>
 *   <li>(c) source-search / architecture / test-coverage / fix-context must parse as JSON</li>
 *   <li>(d) {@code get <id>} must NOT start with "Artifact:" (text renderer bug)</li>
 * </ul>
 */
class CliJsonRegressionLockTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    // (a) trace must NOT emit the record .toString() representation
    @Test
    void traceJsonMustNotContainTracePathResultToString() throws Exception {
        CliTestFixture.StubFacade facade = CliTestFixture.facade();

        CliTestFixture.Invocation inv = CliTestFixture.run(facade,
                "traverse", CliTestFixture.KNOWN_SOURCE_ID, CliTestFixture.KNOWN_TARGET_ID,
                "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        // Must parse as JSON — not a toString like "TracePathResult[..."
        JsonNode tree = MAPPER.readTree(inv.stdout().strip());
        assertThat(tree).isNotNull();
        assertThat(inv.stdout()).doesNotContain("TracePathResult[");
        assertThat(inv.stdout()).doesNotContain("TracePathResult{");
    }

    // (a) traverse must NOT emit the record .toString() representation
    @Test
    void traverseJsonMustNotContainTraverseResultToString() throws Exception {
        CliTestFixture.StubFacade facade = CliTestFixture.facade();

        CliTestFixture.Invocation inv = CliTestFixture.run(facade,
                "traverse", CliTestFixture.KNOWN_SOURCE_ID,
                "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        JsonNode tree = MAPPER.readTree(inv.stdout().strip());
        assertThat(tree).isNotNull();
        assertThat(inv.stdout()).doesNotContain("TraverseResult[");
        assertThat(inv.stdout()).doesNotContain("TraverseResult{");
    }

    // (b) cluster-for-artifact must be COMPACT (no pretty-print indentation)
    @Test
    void clusterForArtifactJsonMustBeCompactNotPrettyPrinted() throws Exception {
        CliTestFixture.StubFacade facade = CliTestFixture.facade();

        CliTestFixture.Invocation inv = CliTestFixture.run(facade,
                "cluster-info", "--artifact-id", CliTestFixture.KNOWN_ARTIFACT_ID,
                "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        String json = inv.stdout().strip();
        // Parse must succeed
        assertThat(MAPPER.readTree(json)).isNotNull();
        // Must NOT contain pretty-printed indentation inside the JSON body
        assertThat(json).doesNotContain("\n  ");
        assertThat(json).doesNotContain("\n    ");
    }

    // (b) describe-structure must be COMPACT (no pretty-print indentation)
    @Test
    void describeStructureJsonMustBeCompactNotPrettyPrinted() throws Exception {
        CliTestFixture.StubFacade facade = CliTestFixture.facade();

        CliTestFixture.Invocation inv = CliTestFixture.run(facade,
                "describe-structure", CliTestFixture.KNOWN_ARTIFACT_ID,
                "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        String json = inv.stdout().strip();
        assertThat(MAPPER.readTree(json)).isNotNull();
        assertThat(json).doesNotContain("\n  ");
        assertThat(json).doesNotContain("\n    ");
    }

    // (b) list-clusters must be COMPACT
    @Test
    void listClustersJsonMustBeCompactNotPrettyPrinted() throws Exception {
        CliTestFixture.StubFacade facade = CliTestFixture.facade();

        CliTestFixture.Invocation inv = CliTestFixture.run(facade, "cluster-info", "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        String json = inv.stdout().strip();
        assertThat(MAPPER.readTree(json)).isNotNull();
        assertThat(json).doesNotContain("\n  ");
    }

    // (c) source-search must parse as JSON (previously had no format dispatch)
    @org.junit.jupiter.api.io.TempDir
    java.nio.file.Path tempDir;

    @Test
    void sourceSearchJsonMustParseAsJson() throws Exception {
        CliTestFixture.StubFacade facade = CliTestFixture.facade();

        // source-search requires --project-root; use a temp dir that exists
        CliTestFixture.Invocation inv = CliTestFixture.run(facade,
                "source-search", "OrderService",
                "--project-root", tempDir.toString(),
                "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        com.fasterxml.jackson.databind.JsonNode parsed = MAPPER.readTree(inv.stdout().strip());
        assertThat(parsed).isNotNull();
        // Feature 397 (T013a): "OrderService" is a composed name, so this page now carries the
        // front-door hint. Pinned rather than left implicit -- the JSON this test locks is exactly
        // one diagnostic wide, and a second advisory appearing here would be a silent widening.
        assertThat(parsed.get("diagnostics")).hasSize(1);
        assertThat(parsed.get("diagnostics").get(0).get("code").asText())
                .isEqualTo("source.identifier_shaped_query");
    }

    // (c) architecture must parse as JSON (previously had no format dispatch)
    @Test
    void architectureJsonMustParseAsJson() throws Exception {
        CliTestFixture.StubFacade facade = CliTestFixture.facade();

        CliTestFixture.Invocation inv = CliTestFixture.run(facade, "architecture", "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        assertThat(MAPPER.readTree(inv.stdout().strip())).isNotNull();
    }

    // (c) test-coverage must parse as JSON (previously had no format dispatch)
    @Test
    void testCoverageJsonMustParseAsJson() throws Exception {
        CliTestFixture.StubFacade facade = CliTestFixture.facade();

        CliTestFixture.Invocation inv = CliTestFixture.run(facade,
                "test-coverage", CliTestFixture.KNOWN_ARTIFACT_ID,
                "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        assertThat(MAPPER.readTree(inv.stdout().strip())).isNotNull();
    }

    // (c) fix-context must parse as JSON (previously had no format dispatch)
    @Test
    void fixContextJsonMustParseAsJson() throws Exception {
        CliTestFixture.StubFacade facade = CliTestFixture.facade();

        CliTestFixture.Invocation inv = CliTestFixture.run(facade,
                "fix-context", CliTestFixture.KNOWN_ARTIFACT_ID,
                "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        assertThat(MAPPER.readTree(inv.stdout().strip())).isNotNull();
    }

    // (d) get <id> --format json must NOT start with "Artifact:" (text renderer)
    @Test
    void getJsonMustNotStartWithArtifactText() throws Exception {
        CliTestFixture.StubFacade facade = CliTestFixture.facade();

        CliTestFixture.Invocation inv = CliTestFixture.run(facade,
                "get", CliTestFixture.KNOWN_ARTIFACT_ID, "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        assertThat(inv.stdout()).doesNotStartWith("Artifact:");
        assertThat(inv.stdout()).doesNotContain("Artifact: ");
        // Must parse as JSON
        assertThat(MAPPER.readTree(inv.stdout().strip())).isNotNull();
    }
}
