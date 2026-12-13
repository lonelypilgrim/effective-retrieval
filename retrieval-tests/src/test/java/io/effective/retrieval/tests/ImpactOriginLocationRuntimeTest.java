package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.cli.JavaRetrievalCli;
import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.tools.GetArtifactTool;
import io.effective.retrieval.mcp.tools.ImpactTool;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 512 (T014, SC-001) — impact's {@code originLocation} and {@code impact.depth_limit_reached}, end to end:
 * real Java and MyBatis sources, the real plugin set (ServiceLoader, as shipped), the CLI's own {@code index}, then
 * the MCP tool's {@code handle} and the CLI's {@code impact} command.
 *
 * <p>The comparison target is {@code get_artifact}'s served {@code location} for the same id. Both surfaces derive
 * the location through one rule, so this pins that the two cannot drift on a real index, for a class, a method, a
 * table and an honest-zero subject.
 *
 * <p>The depth leg is a differential on the real index rather than a hand-counted chain: the diagnostic must fire
 * at {@code maxDepth k} exactly when {@code maxDepth k + 1} returns a row id the {@code k} reply lacks. The test
 * also requires at least one firing and one quiet {@code k}, so it cannot pass with the diagnostic always on or
 * always off.
 */
class ImpactOriginLocationRuntimeTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String DEPTH_CODE = "impact.depth_limit_reached";

    private static final String SERVICE = "java.class:com.acme.inventory.InventoryService";
    private static final String DAO_METHOD = "java.method:com.acme.inventory.InventoryDao#reserve(String)";
    private static final String TABLE = "db.table:catalog=@missing;schema=@missing;table=u:INVENTORY";
    private static final String CHAIN_A = "java.method:com.acme.chain.A#a()";

    @TempDir
    Path projectRoot;

    private RetrievalCliFacade cli;
    private McpRetrievalFacade mcp;

    @BeforeEach
    void indexAndBind() throws Exception {
        InventoryFixture.write(projectRoot);
        write("src/main/java/com/acme/chain/A.java", "package com.acme.chain;\npublic class A {\n"
                + "    public int a() {\n        return 1;\n    }\n}\n");
        write("src/main/java/com/acme/chain/B.java", "package com.acme.chain;\npublic class B {\n"
                + "    public int b(A x) {\n        return x.a();\n    }\n}\n");
        write("src/main/java/com/acme/chain/C.java", "package com.acme.chain;\npublic class C {\n"
                + "    public int c(B x) {\n        return x.b(new A());\n    }\n}\n");
        write("src/main/java/com/acme/chain/D.java", "package com.acme.chain;\npublic class D {\n"
                + "    public int d(C x) {\n        return x.c(new B());\n    }\n}\n");
        cli = RetrievalCliFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        cli.index(projectRoot);
        mcp = McpRetrievalFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        mcp.switchProject(projectRoot);
    }

    @Test
    void originLocationEqualsGetArtifactLocationForClassMethodTableAndHonestZero() {
        for (String id : List.of(SERVICE, DAO_METHOD, TABLE, InventoryFixture.DAO, InventoryFixture.STATEMENT)) {
            ImpactResult result = new ImpactTool(mcp).handle(Map.of("artifactId", id));
            assertReallyIndexed(result, id);
            Map<String, Object> payload = ImpactTool.toPayload(result);

            assertThat(payload.get("originLocation")).as("originLocation of %s", id)
                    .isNotNull()
                    .isEqualTo(getArtifactLocation(id));
            assertThat(new ArrayList<>(payload.keySet()))
                    .as("originLocation sits right after originArtifactId for %s", id)
                    .containsSubsequence("originArtifactId", "originLocation");
            assertThat(keyAfter(payload, "originArtifactId")).isEqualTo("originLocation");
        }
        // The honest zero: the service has no dependent in this fixture, and still says where it is.
        ImpactResult zero = new ImpactTool(mcp).handle(Map.of("artifactId", SERVICE));
        assertThat(zero.impacted()).isEmpty();
        assertThat(zero.originLocation()).isNotNull();
        assertThat(zero.originLocation().path()).isEqualTo(InventoryFixture.SERVICE_PATH);
        assertThat(zero.originLocation().startLine()).isNotNull();
        // The table is a non-Java subject; its location is whatever get_artifact serves for it (compared above),
        // and it must name a real file rather than fall to UNKNOWN on a real index.
        ImpactResult table = new ImpactTool(mcp).handle(Map.of("artifactId", TABLE));
        assertThat(table.originLocation().path()).isNotNull();
    }

    @Test
    void unknownIdHasNoOriginLocation() {
        String missing = "java.class:com.acme.inventory.Missing";
        ImpactResult result = new ImpactTool(mcp).handle(Map.of("artifactId", missing));

        assertThat(result.freshnessState()).isNotEqualTo(GenerationFreshnessState.NOT_INDEXED);
        assertThat(result.diagnostics()).extracting(Diagnostic::code).contains("impact.artifact_not_found");
        assertThat(result.originLocation()).isNull();
        assertThat(ImpactTool.toPayload(result)).doesNotContainKey("originLocation");
    }

    @Test
    void depthDiagnosticFiresExactlyWhenOneMoreLevelAddsARowOnTheRealIndex() {
        int fired = 0;
        int quiet = 0;
        for (int depthK = 1; depthK <= 6; depthK++) {
            final int k = depthK;
            ImpactResult atK = impactAt(CHAIN_A, k);
            ImpactResult atNext = impactAt(CHAIN_A, k + 1);
            assertReallyIndexed(atK, CHAIN_A);
            Set<String> grown = new HashSet<>(ids(atNext));
            grown.removeAll(ids(atK));
            List<Diagnostic> depth = atK.diagnostics().stream().filter(d -> DEPTH_CODE.equals(d.code())).toList();

            if (grown.isEmpty()) {
                quiet++;
                assertThat(depth).as("maxDepth %d adds nothing at %d, so no disclosure", k, k + 1).isEmpty();
            } else {
                fired++;
                assertThat(depth).as("maxDepth %d: %d grows by %s", k, k + 1, grown).singleElement()
                        .satisfies(d -> {
                            assertThat(d.details()).containsEntry("maxDepth", k);
                            assertThat(d.affectedArtifactIds()).containsExactly(CHAIN_A);
                        });
            }
        }
        // Non-vacuity: the chain is long enough to fire at the shallow depths and short enough to go quiet.
        assertThat(fired).isGreaterThanOrEqualTo(2);
        assertThat(quiet).isGreaterThanOrEqualTo(1);
        // The method's direct caller is the depth-1 row, so maxDepth 1 is a real cut.
        assertThat(ids(impactAt(CHAIN_A, 1))).contains("java.method:com.acme.chain.B#b(A)");
    }

    @Test
    void cliJsonCarriesTheSameOriginLocationAndTheDepthDiagnostic() throws Exception {
        JsonNode page = MAPPER.readTree(runCli("impact", DAO_METHOD, "--format", "json"));
        assertThat(page.path("originLocation")).isEqualTo(MAPPER.valueToTree(getArtifactLocation(DAO_METHOD)));
        List<String> keys = new ArrayList<>();
        page.fieldNames().forEachRemaining(keys::add);
        assertThat(keys.get(keys.indexOf("originArtifactId") + 1)).isEqualTo("originLocation");

        JsonNode cut = MAPPER.readTree(runCli("impact", CHAIN_A, "--max-depth", "1", "--format", "json"));
        List<String> codes = new ArrayList<>();
        cut.path("diagnostics").forEach(d -> codes.add(d.path("code").asText()));
        assertThat(codes).contains(DEPTH_CODE);

        String plain = runCli("impact", DAO_METHOD, "--format", "plain");
        assertThat(plain).contains("origin location: " + InventoryFixture.DAO_PATH + ":");
    }

    private ImpactResult impactAt(String id, int maxDepth) {
        return new ImpactTool(mcp).handle(Map.of("artifactId", id, "maxDepth", maxDepth, "maxResults", 200));
    }

    private static List<String> ids(ImpactResult result) {
        return result.impacted().stream().map(ImpactHop::artifactId).toList();
    }

    private Object getArtifactLocation(String id) {
        Map<String, Object> artifact = GetArtifactTool.toPayload(new GetArtifactTool(mcp).handle(Map.of("artifactId", id)));
        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) artifact.get("result");
        assertThat(result).as("get_artifact resolves %s", id).isNotNull();
        return result.get("location");
    }

    private static String keyAfter(Map<String, Object> payload, String key) {
        List<String> keys = new ArrayList<>(payload.keySet());
        return keys.get(keys.indexOf(key) + 1);
    }

    private static void assertReallyIndexed(ImpactResult result, String id) {
        assertThat(result.freshnessState()).as("freshness for %s", id).isNotEqualTo(GenerationFreshnessState.NOT_INDEXED);
        assertThat(result.diagnostics()).as("diagnostics for %s", id).extracting(Diagnostic::code)
                .doesNotContain("impact.artifact_not_found");
    }

    private String runCli(String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int exit = JavaRetrievalCli.execute(args, cli, new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
        assertThat(exit).as("CLI exit; stderr: %s", err.toString(StandardCharsets.UTF_8)).isZero();
        return out.toString(StandardCharsets.UTF_8);
    }

    private void write(String relative, String content) throws Exception {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }
}
