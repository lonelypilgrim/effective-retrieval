package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.tools.ExplainStackTraceTool;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 193 (FR-036/FR-037/SC-001 — T071, assume-gated corpus probes) — the REAL served read
 * path on BOTH standing corpora: handcrafted traces built ONLY from probed facts
 * ({@code specs/193-stack-trace-ingester/fixtures-probes.md}) are submitted through the REAL MCP
 * tool handler bound via {@code switchProject} (never per-call projectRoot — 172/191 lesson), and
 * the SERVED bytes are asserted for exact artifactIds, bands, and evidence (the 149 gate: a real
 * served artifact, not an in-memory stand-in).
 *
 * <p>PC4: these traces are deliberately SMALL (&lt;32,768 B served → the DIRECT branch is what is
 * asserted); the deliberately LARGE deferral fixture lives in {@code ExplainStackTraceMaddSeamTest}.
 * PCQ1/PC1: the traces use the REAL JDK11+ rendering ({@code app//} + {@code java.base/}
 * class-position prefixes).
 */
class ExplainStackTraceCorpusRoundTripTest {

    private static JsonNode serve(Path root, String trace) throws Exception {
        McpRetrievalFacade facade =
                McpRetrievalFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        facade.switchProject(root);
        ExplainStackTraceTool tool = new ExplainStackTraceTool(facade);
        String served = ResponseJson.toJson(tool.handle(Map.of("stackTrace", trace)));
        // PC4: the direct branch must be what we assert — genuinely under the deferral threshold.
        assertThat(served.getBytes(StandardCharsets.UTF_8).length).isLessThan(32_768);
        return ResponseJson.mapper().readTree(served);
    }

    private static Path corpus(String property, String fallback) {
        Path root = Path.of(System.getProperty(property, fallback));
        assumeTrue(Files.isDirectory(root), root + " not present - skipping (manual corpus probe)");
        assumeTrue(Files.exists(IndexingCoordinator.graphSnapshotPath(root)),
                root + " not indexed - skipping");
        return root;
    }

    @Test
    void openMrsServedRoundTripResolvesProbedOverloadsByLineAndRecommendsTheDeepestCause()
            throws Exception {
        Path root = corpus("er.openmrs.root", "/home/maks/projects/openmrs-core");
        // Probed: Allergies#add(Allergy) L43-48, #add(int,Allergy) L82-87 (fixtures-probes.md).
        JsonNode tree = serve(root, """
                java.lang.IllegalStateException: allergy save failed
                \tat java.base/java.util.ArrayList.forEach(ArrayList.java:1604)
                \tat app//org.openmrs.Allergies.add(Allergies.java:45)
                Caused by: java.lang.NullPointerException: allergen
                \tat app//org.openmrs.Allergies.add(Allergies.java:84)
                \t... 5 more
                """);

        assertThat(tree.path("status").asText()).isEqualTo("ok");
        JsonNode frames = tree.path("frames");
        assertThat(frames).hasSize(3);
        // SC-001: 100% of project-owned frames resolve to the correct known ids at the right band.
        assertThat(frames.get(0).path("unmappedReason").asText()).isEqualTo("jdk");
        assertThat(frames.get(1).path("status").asText()).isEqualTo("exact");
        assertThat(frames.get(1).path("confidence").asText()).isEqualTo("EXACT");
        assertThat(frames.get(1).path("artifactId").asText())
                .isEqualTo("java.method:org.openmrs.Allergies#add(Allergy)");
        assertThat(frames.get(1).path("evidence").path("path").asText())
                .isEqualTo("api/src/main/java/org/openmrs/Allergies.java");
        assertThat(frames.get(1).path("evidence").path("lineStart").asInt()).isEqualTo(43);
        assertThat(frames.get(1).path("evidence").path("lineEnd").asInt()).isEqualTo(48);
        assertThat(frames.get(2).path("artifactId").asText())
                .isEqualTo("java.method:org.openmrs.Allergies#add(int,Allergy)");
        // The deepest cause's topmost project frame wins.
        assertThat(tree.path("recommendation").path("status").asText()).isEqualTo("resolved");
        assertThat(tree.path("recommendation").path("artifactId").asText())
                .isEqualTo("java.method:org.openmrs.Allergies#add(int,Allergy)");
        assertThat(tree.path("recommendation").path("suggestedCall").path("arguments")
                .path("artifactId").asText())
                .isEqualTo("java.method:org.openmrs.Allergies#add(int,Allergy)");
        // Determinism on the served read path: a second identical call is byte-identical.
        JsonNode again = serve(root, """
                java.lang.IllegalStateException: allergy save failed
                \tat java.base/java.util.ArrayList.forEach(ArrayList.java:1604)
                \tat app//org.openmrs.Allergies.add(Allergies.java:45)
                Caused by: java.lang.NullPointerException: allergen
                \tat app//org.openmrs.Allergies.add(Allergies.java:84)
                \t... 5 more
                """);
        assertThat(again).isEqualTo(tree);
    }

    @Test
    void openMrsUnknownSourceOverloadIsServedAmbiguousWithBothProbedCandidates() throws Exception {
        Path root = corpus("er.openmrs.root", "/home/maks/projects/openmrs-core");
        JsonNode tree = serve(root, "\tat org.openmrs.Allergies.add(Unknown Source)\n");
        JsonNode frame = tree.path("frames").get(0);
        assertThat(frame.path("status").asText()).isEqualTo("ambiguous_overload");
        assertThat(frame.path("candidates")).extracting(c -> c.path("artifactId").asText())
                .containsExactly(
                        "java.method:org.openmrs.Allergies#add(Allergy)",
                        "java.method:org.openmrs.Allergies#add(int,Allergy)");
        assertThat(tree.path("recommendation").path("status").asText()).isEqualTo("ambiguous");
        assertThat(tree.path("recommendation").has("suggestedCall")).isFalse();
    }

    @Test
    void shopizerServedRoundTripResolvesProbedFactsAndRecommendsTheDeepestCause() throws Exception {
        Path root = corpus("er.shopizer.root", "/home/maks/projects/shopizer");
        // Probed (shopizer @ 6a4a0a65): DroolsBeanFactory#getKieSession() L64-79 /
        // #getKieSession(Resource) L81-95; ApplicationSearchConfiguration#getClusterName() L28-30.
        JsonNode tree = serve(root, """
                java.lang.RuntimeException: rules engine failure
                \tat app//com.salesmanager.core.business.configuration.DroolsBeanFactory.getKieSession(DroolsBeanFactory.java:70)
                \tat java.base/java.util.Optional.orElseThrow(Optional.java:403)
                Caused by: java.io.IOException: resource unavailable
                \tat app//com.salesmanager.core.business.configuration.ApplicationSearchConfiguration.getClusterName(ApplicationSearchConfiguration.java:29)
                \t... 2 more
                """);

        assertThat(tree.path("status").asText()).isEqualTo("ok");
        JsonNode frames = tree.path("frames");
        assertThat(frames).hasSize(3);
        // Line 70 falls in [64,79] → the () overload, NOT (Resource) (line disambiguation).
        assertThat(frames.get(0).path("status").asText()).isEqualTo("exact");
        assertThat(frames.get(0).path("artifactId").asText()).isEqualTo(
                "java.method:com.salesmanager.core.business.configuration.DroolsBeanFactory#getKieSession()");
        assertThat(frames.get(0).path("evidence").path("lineStart").asInt()).isEqualTo(64);
        assertThat(frames.get(0).path("evidence").path("lineEnd").asInt()).isEqualTo(79);
        assertThat(frames.get(1).path("unmappedReason").asText()).isEqualTo("jdk");
        assertThat(frames.get(2).path("artifactId").asText()).isEqualTo(
                "java.method:com.salesmanager.core.business.configuration.ApplicationSearchConfiguration#getClusterName()");
        assertThat(tree.path("recommendation").path("artifactId").asText()).isEqualTo(
                "java.method:com.salesmanager.core.business.configuration.ApplicationSearchConfiguration#getClusterName()");
        assertThat(tree.path("unmappedSummary").path("jdk").asInt()).isEqualTo(1);
        assertThat(tree.path("unmappedSummary").path("total").asInt()).isEqualTo(1);
    }
}
