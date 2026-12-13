package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.testsupport.AwaitUntil;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 265 US3 (FR-007/FR-008/FR-010/FR-011a): {@code quality_report} root resolution.
 *
 * <p>An explicit {@code projectRoot} always wins; a blank/omitted root inherits the bound/auto-bound
 * project (mirroring {@code manage_project_index action=inspect}); nothing bindable yields the same
 * inspect-style not-bound envelope (no throw, no silent cwd LOC report); a valid-but-unindexed root
 * still returns the full LOC payload with a degraded {@code linkResolution} block. Built on the REAL
 * {@code McpServerMain} gateway over a controllable {@link McpRetrievalFacade} so the registration
 * wiring (not just the tool record) is under test.
 */
class QualityReportBoundProjectContractTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir
    Path tempDir;

    // -- (a) bound present, no explicit projectRoot -> reports bound root (FR-007) ----------------
    @Test
    @SuppressWarnings("unchecked")
    void boundProjectWithoutExplicitRootReportsTheBoundRoot() throws Exception {
        Path bound = indexableProject(tempDir.resolve("bound"), 4, 12);
        McpRetrievalFacade facade = facade();
        McpToolGateway gateway = gatewayFor(facade);
        indexAndAwaitFresh(gateway, facade, bound);

        Map<String, Object> payload = (Map<String, Object>) gateway.invoke("quality_report", Map.of());

        // verification: inherited the bound root; full LOC payload (4 prod / 12 test → 3.000, passes).
        assertThat(payload.get("projectRoot")).isEqualTo(bound.toAbsolutePath().normalize().toString());
        assertThat(payload.get("productionJavaLoc")).isEqualTo(4);
        assertThat(payload.get("executableTestLoc")).isEqualTo(12);
        assertThat(payload.get("testToProductionRatio")).isEqualTo("3.000");
        assertThat(payload.get("passed")).isEqualTo(true);
        assertThat(payload).containsKey("linkResolution");
    }

    // -- (b) explicit differs from bound -> explicit wins (FR-008) --------------------------------
    @Test
    @SuppressWarnings("unchecked")
    void explicitRootWinsOverTheBoundProject() throws Exception {
        Path bound = indexableProject(tempDir.resolve("bound"), 4, 12);
        Path explicit = indexableProject(tempDir.resolve("explicit"), 6, 6);
        McpRetrievalFacade facade = facade();
        McpToolGateway gateway = gatewayFor(facade);
        indexAndAwaitFresh(gateway, facade, bound);

        Map<String, Object> payload = (Map<String, Object>) gateway.invoke("quality_report",
                Map.of("projectRoot", explicit.toString()));

        // verification: the EXPLICIT (non-bound) root is reported; its 6/6 → 1.000 verdict, not bound's.
        assertThat(payload.get("projectRoot")).isEqualTo(explicit.toAbsolutePath().normalize().toString());
        assertThat(payload.get("productionJavaLoc")).isEqualTo(6);
        assertThat(payload.get("executableTestLoc")).isEqualTo(6);
        assertThat(payload.get("testToProductionRatio")).isEqualTo("1.000");
        assertThat(payload.get("passed")).isEqualTo(false);
    }

    // -- (8a) no explicit, auto-bind SUCCEEDS via env override -> full LOC payload + resolved root --
    @Test
    @SuppressWarnings("unchecked")
    void autoBindSuccessViaEnvOverrideReturnsFullLocPayloadForResolvedRoot() throws Exception {
        Path root = indexableProject(tempDir.resolve("env"), 4, 12);
        McpRetrievalFacade facade = facade();
        McpToolGateway gateway = gatewayFor(facade);
        // index it (so the on-disk manifest is FRESH) but DO NOT leave it bound: a fresh facade
        // auto-binds via the env override on the first quality_report call.
        indexAndAwaitFresh(gateway, facade, root);
        McpRetrievalFacade autoBindFacade = facade();
        autoBindFacade.setAutoBindEnvForTest(() -> root.toString());
        McpToolGateway autoBindGateway = gatewayFor(autoBindFacade);

        Map<String, Object> payload = (Map<String, Object>) autoBindGateway.invoke("quality_report", Map.of());

        assertThat(payload.get("projectRoot")).isEqualTo(root.toAbsolutePath().normalize().toString());
        assertThat(payload.get("productionJavaLoc")).isEqualTo(4);
        assertThat(payload.get("executableTestLoc")).isEqualTo(12);
        assertThat(payload).containsKey("linkResolution");
    }

    // -- (8b) nothing bindable -> inspect-style not-bound envelope (no throw, no LOC report) -------
    @Test
    @SuppressWarnings("unchecked")
    void nothingBindableReturnsInspectStyleNotBoundEnvelope() throws Exception {
        McpRetrievalFacade facade = facade();
        facade.setAutoBindEnvForTest(() -> null);
        facade.setAutoBindCandidatesForTest(List::of);
        McpToolGateway gateway = gatewayFor(facade);

        Map<String, Object> notBound = (Map<String, Object>) gateway.invoke("quality_report", Map.of());

        // verification: same not-bound contract as manage_project_index action=inspect when unbound —
        // a status envelope (NOT_INDEXED), NOT a LOC payload; no throw, no silent cwd report. The
        // envelope MUST equal the precedent inspect tool's unbound payload field-for-field (guards
        // against future field drift), and MUST carry none of the LOC/264 keys.
        Map<String, Object> inspect = (Map<String, Object>) gateway.invoke("manage_project_index",
                Map.of("action", "inspect"));
        assertThat(notBound.get("freshness")).isEqualTo("NOT_INDEXED");
        // Field-for-field equality EXCEPT the inherently per-call `requestedAt` timestamp (each
        // indexStatus() call stamps its own now); every other key+value must match the precedent.
        assertThat(withoutTimestamps(notBound)).isEqualTo(withoutTimestamps(inspect));
        assertThat(notBound).doesNotContainKeys("productionJavaLoc", "executableTestLoc",
                "testToProductionRatio", "passed", "testLocGap", "modules", "linkResolution");
    }

    // -- (8c) explicit root resolves but project NOT indexed -> full LOC + degraded linkResolution -
    @Test
    @SuppressWarnings("unchecked")
    void explicitUnindexedRootReturnsFullLocWithDegradedLinkResolution() throws Exception {
        Path root = indexableProject(tempDir.resolve("unindexed"), 4, 12);
        McpToolGateway gateway = gatewayFor(facade());

        // action: explicit valid dir, NEVER indexed (no .effective-retrieval manifest on disk).
        Map<String, Object> payload = (Map<String, Object>) gateway.invoke("quality_report",
                Map.of("projectRoot", root.toString()));

        // verification: LOC is filesystem-derived → full payload; linkResolution degrades to not-indexed.
        assertThat(payload.get("productionJavaLoc")).isEqualTo(4);
        assertThat(payload.get("executableTestLoc")).isEqualTo(12);
        assertThat(payload.get("passed")).isEqualTo(true);
        Map<String, Object> linkResolution = (Map<String, Object>) payload.get("linkResolution");
        assertThat(linkResolution.get("available")).isEqualTo(false);
        assertThat(linkResolution.get("unavailableReason")).isEqualTo("not-indexed");
    }

    // -- (8d) bound present + MALFORMED explicit root -> stable error, bound NOT used (FR-008) -----
    @Test
    @SuppressWarnings("unchecked")
    void malformedExplicitRootErrorsAndDoesNotFallBackToBound() throws Exception {
        Path bound = indexableProject(tempDir.resolve("bound"), 4, 12);
        Path missing = tempDir.resolve("does-not-exist");
        McpRetrievalFacade facade = facade();
        McpToolGateway gateway = gatewayFor(facade);
        indexAndAwaitFresh(gateway, facade, bound);

        // action + verification: the explicit (invalid) root throws the stable guard; the handler MUST NOT
        // silently substitute the bound project. (The report(...) "Missing or invalid project_root" guard.)
        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                        gateway.invoke("quality_report", Map.of("projectRoot", missing.toString())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Missing or invalid project_root");
    }

    // -- (8e) NO bound + MALFORMED explicit root -> same stable error, no auto-bind substitution ---
    @Test
    void malformedExplicitRootWithNoBoundProjectStillErrorsWithoutAutoBindSubstitution() {
        Path missing = tempDir.resolve("does-not-exist");
        McpRetrievalFacade facade = facade();
        facade.setAutoBindEnvForTest(() -> null);
        facade.setAutoBindCandidatesForTest(List::of);
        McpToolGateway gateway = gatewayFor(facade);

        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                        gateway.invoke("quality_report", Map.of("projectRoot", missing.toString())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Missing or invalid project_root");
    }

    // -- T016: schema accepts omitted projectRoot + input-shape parity (omitted/""/"   "/null) ----
    @Test
    void schemaDoesNotRequireProjectRootAndAllBlankShapesTakeTheBoundInheritancePath() throws Exception {
        // schema: projectRoot is NOT in inputSchema.required (it never was; the constraint was handler-only)
        JsonNode schema = JSON.readTree(Files.readString(Path.of(
                "src/main/resources/mcp/tools/quality_report.schema.json")));
        JsonNode inputRequired = schema.path("inputSchema").path("required");
        assertThat(inputRequired.isMissingNode() || !inputRequired.toString().contains("projectRoot")).isTrue();

        // input-shape parity: omitted, "", "   ", and JSON null all take the bound-inheritance path
        // identically (all isBlank()). With nothing bindable, each yields the SAME not-bound envelope.
        for (Map<String, Object> args : blankProjectRootShapes()) {
            McpRetrievalFacade facade = facade();
            facade.setAutoBindEnvForTest(() -> null);
            facade.setAutoBindCandidatesForTest(List::of);
            McpToolGateway gateway = gatewayFor(facade);
            @SuppressWarnings("unchecked")
            Map<String, Object> payload = (Map<String, Object>) gateway.invoke("quality_report", args);
            assertThat(payload.get("freshness")).as("shape %s", args).isEqualTo("NOT_INDEXED");
            assertThat(payload).doesNotContainKey("productionJavaLoc");
        }
    }

    /** Copy without the per-call timestamp keys so two not-bound envelopes compare deterministically. */
    private static Map<String, Object> withoutTimestamps(Map<String, Object> payload) {
        Map<String, Object> copy = new HashMap<>(payload);
        copy.remove("requestedAt");
        copy.remove("startedAt");
        copy.remove("completedAt");
        return copy;
    }

    private static List<Map<String, Object>> blankProjectRootShapes() {
        Map<String, Object> omitted = Map.of();
        Map<String, Object> empty = Map.of("projectRoot", "");
        Map<String, Object> whitespace = Map.of("projectRoot", "   ");
        Map<String, Object> jsonNull = new HashMap<>();
        jsonNull.put("projectRoot", null);
        return List.of(omitted, empty, whitespace, jsonNull);
    }

    // ---- harness ----

    private static McpRetrievalFacade facade() {
        return McpRetrievalFacade.withRuntimeFactory(
                RetrievalRuntimeFactory.withPlugins(List.of(new io.effective.retrieval.core.runtime.index
                        .SnapshotTestFixtures.MinimalPlugin())));
    }

    private static McpToolGateway gatewayFor(McpRetrievalFacade facade) {
        return McpServerMain.gatewayForTier(true, facade, RetrievalRuntimeFactory.withPlugins(
                List.of(new io.effective.retrieval.core.runtime.index.SnapshotTestFixtures.MinimalPlugin())));
    }

    @SuppressWarnings("unchecked")
    private void indexAndAwaitFresh(McpToolGateway gateway, McpRetrievalFacade facade, Path root)
            throws Exception {
        gateway.invoke("manage_project_index", Map.of("action", "reindex", "projectRoot", root.toString()));
        AwaitUntil.awaitUntil(() -> {
            Map<String, Object> status = (Map<String, Object>) gateway.invoke("manage_project_index",
                    Map.of("action", "inspect", "projectRoot", root.toString()));
            return "SUCCEEDED".equals(status.get("state"));
        }, Duration.ofSeconds(10));
        // bind the now-FRESH project as the active root (mirrors a session bind for the no-arg path).
        facade.switchProject(root);
    }

    /**
     * Build a single-module Maven project whose production source measures EXACTLY {@code prodLoc}
     * executable LOC and test source EXACTLY {@code testLoc}, enough to index and to measure a
     * deterministic ratio. (Counts the {@code class}/method-signature lines plus N body statements.)
     */
    private static Path indexableProject(Path root, int prodLoc, int testLoc) throws Exception {
        write(root.resolve("pom.xml"), """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <packaging>pom</packaging>
                  <modules>
                    <module>module-a</module>
                  </modules>
                </project>
                """);
        write(root.resolve("module-a/pom.xml"), """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <packaging>jar</packaging>
                </project>
                """);
        write(root.resolve("module-a/src/main/java/example/Svc.java"), classWithExecutableLoc("Svc", prodLoc));
        write(root.resolve("module-a/src/test/java/example/SvcTest.java"),
                classWithExecutableLoc("SvcTest", testLoc));
        return root;
    }

    /**
     * A class measuring EXACTLY {@code executableLoc} (>= 2) lines under FeatureLocCounter's rules: the
     * {@code class X {} line and the {@code void run() {} signature each count (1 + 1), plus
     * {@code executableLoc - 2} body statements. {@code package}/blank/{@code }} lines are excluded.
     */
    private static String classWithExecutableLoc(String name, int executableLoc) {
        int bodyLines = executableLoc - 2;
        StringBuilder body = new StringBuilder();
        for (int i = 0; i < bodyLines; i++) {
            body.append("        int v").append(i).append(" = ").append(i).append(";\n");
        }
        return "package example;\n\nclass " + name + " {\n    void run() {\n" + body + "    }\n}\n";
    }

    private static void write(Path path, String content) throws Exception {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);
    }
}
